package com.kifaa.ledger.service;

import com.kifaa.ledger.domain.AccountKind;
import com.kifaa.ledger.domain.JournalDraft;
import com.kifaa.ledger.domain.JournalDraft.Direction;
import com.kifaa.ledger.domain.JournalDraft.Line;
import com.kifaa.ledger.domain.LedgerAccount;
import com.kifaa.ledger.domain.LedgerEntry;
import com.kifaa.ledger.domain.LedgerJournal;
import com.kifaa.ledger.repository.LedgerAccountRepository;
import com.kifaa.ledger.repository.LedgerEntryRepository;
import com.kifaa.ledger.repository.LedgerJournalRepository;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Seul point d'écriture du grand livre (source unique de vérité).
 * - journaux équilibrés débit = crédit (sinon refus) ;
 * - idempotence par clé unique : rejouer la même opération renvoie le journal existant ;
 * - verrous pessimistes sur les comptes touchés, dans un ordre stable ;
 * - aucun compte ne peut devenir négatif ;
 * - écritures immuables (triggers SQL) ; correction par écriture inverse uniquement.
 */
@Service
public class LedgerService {

    public record PostResult(LedgerJournal journal, boolean alreadyPosted) {
    }

    private static final DateTimeFormatter REF_DATE = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final LedgerAccountRepository accounts;
    private final LedgerJournalRepository journals;
    private final LedgerEntryRepository entries;
    private final AccountProvisioner provisioner;
    private final AppEnvironment env;
    private final Clock clock;

    public LedgerService(LedgerAccountRepository accounts, LedgerJournalRepository journals, LedgerEntryRepository entries,
                         AccountProvisioner provisioner, AppEnvironment env, Clock clock) {
        this.accounts = accounts;
        this.journals = journals;
        this.entries = entries;
        this.provisioner = provisioner;
        this.env = env;
        this.clock = clock;
    }

    // ---------- Codes de comptes ----------

    public String userAccount(Long userId, AccountKind kind) {
        String code = LedgerAccount.userCode(userId, kind, env.financial());
        provisioner.ensure(code, userId, kind, env.financial());
        return code;
    }

    public String platformCommissionAccount() {
        String code = LedgerAccount.systemCode(AccountKind.PLATFORM_COMMISSION, null, env.financial());
        provisioner.ensure(code, null, AccountKind.PLATFORM_COMMISSION, env.financial());
        return code;
    }

    public String platformProviderFeesAccount() {
        String code = LedgerAccount.systemCode(AccountKind.PLATFORM_PROVIDER_FEES, null, env.financial());
        provisioner.ensure(code, null, AccountKind.PLATFORM_PROVIDER_FEES, env.financial());
        return code;
    }

    public String platformTransferFeesAccount() {
        String code = LedgerAccount.systemCode(AccountKind.PLATFORM_TRANSFER_FEES, null, env.financial());
        provisioner.ensure(code, null, AccountKind.PLATFORM_TRANSFER_FEES, env.financial());
        return code;
    }

    public String platformAdjustmentsAccount() {
        String code = LedgerAccount.systemCode(AccountKind.PLATFORM_ADJUSTMENTS, null, env.financial());
        provisioner.ensure(code, null, AccountKind.PLATFORM_ADJUSTMENTS, env.financial());
        return code;
    }

    /** Solde d'un compte utilisateur lu SOUS VERROU (le moteur financier calcule à partir d'un SD figé). */
    @Transactional(propagation = Propagation.MANDATORY)
    public long lockedUserBalance(Long userId, AccountKind kind) {
        String code = userAccount(userId, kind);
        return accounts.lockByCodes(Set.of(code)).stream().findFirst().map(this::balance).orElse(0L);
    }

    public String providerClearingAccount(String providerCode) {
        String code = LedgerAccount.systemCode(AccountKind.PROVIDER_CLEARING, providerCode, env.financial());
        provisioner.ensure(code, null, AccountKind.PROVIDER_CLEARING, env.financial());
        return code;
    }

    // ---------- Écriture ----------

    @Transactional(propagation = Propagation.MANDATORY)
    public PostResult post(JournalDraft draft, Long relatedTransactionId, String relatedReference, Long actorUserId) {
        draft.validate();
        var existing = journals.findByIdempotencyKey(draft.idempotencyKey());
        if (existing.isPresent()) {
            return new PostResult(existing.get(), true);
        }
        Set<String> codes = new LinkedHashSet<>();
        draft.lines().forEach(l -> codes.add(l.accountCode()));
        List<LedgerAccount> locked = accounts.lockByCodes(codes);
        if (locked.size() != codes.size()) {
            throw new IllegalStateException("Unknown ledger account in journal " + draft.journalType());
        }
        Map<String, LedgerAccount> byCode = new HashMap<>();
        for (LedgerAccount a : locked) {
            if (!a.getEnvironment().equals(env.financial())) {
                throw new IllegalStateException("Cross-environment posting refused");
            }
            byCode.put(a.getCode(), a);
        }
        // contrôle de non-négativité après mouvement (sous verrou)
        Map<String, Long> delta = new HashMap<>();
        for (Line l : draft.lines()) {
            AccountKind kind = byCode.get(l.accountCode()).getAccountKind();
            boolean increases = (kind.normalSide() == AccountKind.NormalSide.CREDIT) == (l.direction() == Direction.CREDIT);
            delta.merge(l.accountCode(), increases ? l.amount() : -l.amount(), Long::sum);
        }
        for (var e : delta.entrySet()) {
            if (e.getValue() < 0 && !byCode.get(e.getKey()).getAccountKind().mayBeNegative()) {
                long current = balance(byCode.get(e.getKey()));
                if (current + e.getValue() < 0) {
                    throw BusinessException.unprocessable("INSUFFICIENT_FUNDS", "Insufficient balance");
                }
            }
        }
        Instant now = Instant.now(clock);
        LedgerJournal j = journals.save(new LedgerJournal(newReference(now), draft.idempotencyKey(), draft.journalType(),
                env.financial(), relatedTransactionId, relatedReference, draft.description(), null, actorUserId, now));
        for (Line l : draft.lines()) {
            entries.save(new LedgerEntry(j.getId(), byCode.get(l.accountCode()).getId(), l.direction().name(), l.amount(), now));
        }
        return new PostResult(j, false);
    }

    /** Écriture inverse d'un journal (correction autorisée, jamais de suppression). */
    @Transactional(propagation = Propagation.MANDATORY)
    public PostResult reverse(Long journalId, String reason, Long actorUserId) {
        LedgerJournal original = journals.findById(journalId).orElseThrow();
        JournalDraft draft = new JournalDraft("REVERSAL", "reversal:" + journalId, "Reversal of " + original.getReference()
                + " : " + reason);
        Map<Long, String> codeById = new HashMap<>();
        accounts.findAllById(entries.findByJournalId(journalId).stream().map(LedgerEntry::getAccountId).toList())
                .forEach(a -> codeById.put(a.getId(), a.getCode()));
        for (LedgerEntry e : entries.findByJournalId(journalId)) {
            if ("DEBIT".equals(e.getDirection())) {
                draft.credit(codeById.get(e.getAccountId()), e.getAmount());
            } else {
                draft.debit(codeById.get(e.getAccountId()), e.getAmount());
            }
        }
        return post(draft, original.getRelatedTransactionId(), original.getReference(), actorUserId);
    }

    // ---------- Lecture ----------

    public long balance(LedgerAccount a) {
        long debits = entries.sumByDirection(a.getId(), "DEBIT");
        long credits = entries.sumByDirection(a.getId(), "CREDIT");
        return a.getAccountKind().balance(debits, credits);
    }

    @Transactional(readOnly = true)
    public long balanceOf(String code) {
        return accounts.findByCode(code).map(this::balance).orElse(0L);
    }

    @Transactional(readOnly = true)
    public long userBalance(Long userId, AccountKind kind) {
        return balanceOf(LedgerAccount.userCode(userId, kind, env.financial()));
    }

    public boolean isPosted(String idempotencyKey) {
        return journals.findByIdempotencyKey(idempotencyKey).isPresent();
    }

    public Long postedJournalId(String idempotencyKey) {
        return journals.findByIdempotencyKey(idempotencyKey).map(LedgerJournal::getId)
                .orElseThrow(() -> new IllegalStateException("No journal for key " + idempotencyKey));
    }

    /** Solde cumulé de tous les comptes d'un type (selon leur sens normal), environnement courant. */
    @Transactional(readOnly = true)
    public long totalOfKind(AccountKind kind) {
        long cmd = entries.creditMinusDebitByKind(kind, env.financial());
        return kind.normalSide() == AccountKind.NormalSide.CREDIT ? cmd : -cmd;
    }

    /** Variation, depuis {@code since}, du solde cumulé des comptes d'un type. */
    @Transactional(readOnly = true)
    public long totalOfKindSince(AccountKind kind, Instant since) {
        long cmd = entries.creditMinusDebitByKindSince(kind, env.financial(), since);
        return kind.normalSide() == AccountKind.NormalSide.CREDIT ? cmd : -cmd;
    }

    @Transactional(readOnly = true)
    public long globalImbalance() {
        return entries.globalImbalance();
    }

    private static String newReference(Instant now) {
        return "LJ-" + REF_DATE.format(now) + "-" + Hashing.alnumCode(10);
    }
}
