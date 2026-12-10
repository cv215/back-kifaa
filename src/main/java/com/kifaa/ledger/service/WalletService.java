package com.kifaa.ledger.service;

import com.kifaa.ledger.domain.AccountKind;
import com.kifaa.ledger.domain.LedgerAccount;
import com.kifaa.ledger.domain.LedgerEntry;
import com.kifaa.ledger.domain.LedgerJournal;
import com.kifaa.ledger.repository.LedgerAccountRepository;
import com.kifaa.ledger.repository.LedgerEntryRepository;
import com.kifaa.ledger.repository.LedgerJournalRepository;
import com.kifaa.shared.api.PageResponse;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.transaction.repository.TransactionRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Vues de portefeuille DÉRIVÉES du grand livre. Aucun solde stocké.
 * « Ventes » est une vue analytique (somme des nets fournisseur des transactions terminées) :
 * elle ne correspond à aucun compte et ne duplique aucun fonds (CDC §7.1).
 */
@Service
public class WalletService {

    public record Balances(long available, long blocked, long pendingPayout, long referral, long salesRevenue,
                           long incomingInProgress, String environment) {
    }

    public record HistoryLine(Long entryId, String journalReference, String journalType, String account,
                              String direction, long amount, String relatedReference, String description, Instant createdAt) {
    }

    private final LedgerService ledger;
    private final LedgerAccountRepository accounts;
    private final LedgerEntryRepository entries;
    private final LedgerJournalRepository journals;
    private final TransactionRepository transactions;
    private final AppEnvironment env;

    public WalletService(LedgerService ledger, LedgerAccountRepository accounts, LedgerEntryRepository entries,
                         LedgerJournalRepository journals, TransactionRepository transactions, AppEnvironment env) {
        this.ledger = ledger;
        this.accounts = accounts;
        this.entries = entries;
        this.journals = journals;
        this.transactions = transactions;
        this.env = env;
    }

    @Transactional(readOnly = true)
    public Balances balances(Long userId) {
        return new Balances(
                ledger.userBalance(userId, AccountKind.USER_AVAILABLE),
                ledger.userBalance(userId, AccountKind.USER_BLOCKED),
                ledger.userBalance(userId, AccountKind.USER_PENDING_PAYOUT),
                ledger.userBalance(userId, AccountKind.USER_REFERRAL),
                transactions.completedSalesNet(userId),
                transactions.incomingInProgress(userId),
                env.financial());
    }

    @Transactional(readOnly = true)
    public PageResponse<HistoryLine> history(Long userId, Pageable pageable) {
        List<LedgerAccount> mine = accounts.findByOwnerUserIdAndEnvironment(userId, env.financial());
        if (mine.isEmpty()) {
            return new PageResponse<>(List.of(), pageable.getPageNumber(), pageable.getPageSize(), 0, 0);
        }
        Map<Long, LedgerAccount> byId = mine.stream().collect(Collectors.toMap(LedgerAccount::getId, Function.identity()));
        Page<LedgerEntry> page = entries.findByAccountIdInOrderByIdDesc(byId.keySet(), pageable);
        Map<Long, LedgerJournal> js = journals.findByIdIn(page.getContent().stream().map(LedgerEntry::getJournalId).toList())
                .stream().collect(Collectors.toMap(LedgerJournal::getId, Function.identity()));
        return PageResponse.of(page, e -> {
            LedgerJournal j = js.get(e.getJournalId());
            return new HistoryLine(e.getId(), j.getReference(), j.getJournalType(),
                    byId.get(e.getAccountId()).getAccountKind().name(), e.getDirection(), e.getAmount(),
                    j.getRelatedReference(), j.getDescription(), e.getCreatedAt());
        });
    }
}
