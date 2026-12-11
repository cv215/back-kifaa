package com.kifaa.transfer;

import com.kifaa.finance.service.FinancialEngine;
import com.kifaa.finance.service.FinancialEngine.TransferPlan;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.notification.UserNotifier;
import com.kifaa.risk.FinanceGuard;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transfert entre utilisateurs inscrits, appliqué par le moteur financier (règles approuvées et activées par le Super Admin) :
 * l'expéditeur est débité de MT + p×MT (p selon son type), le destinataire crédité de MT, CP = 1,5 % × MT va au solde
 * administratif. Exécution atomique, idempotente, sous verrou.
 */
@Service
public class TransferService {

    /** Aperçu client : jamais de SP. allowed=false et refusalReason renseigné si le solde ne permet pas le transfert. */
    public record Preview(String recipientCode, long amount, long senderFee, long recipientFee, long senderTotal,
                          long recipientNet, String category, int ruleVersion, String ratePercent, boolean allowed,
                          String refusalReason, long maxAmount) {
    }

    private final TransferRepository transfers;
    private final UserRepository users;
    private final FinancialEngine engine;
    private final FinanceGuard guard;
    private final UserNotifier notifier;
    private final AuditService audit;
    private final AppEnvironment env;
    private final Clock clock;

    public TransferService(TransferRepository transfers, UserRepository users, FinancialEngine engine,
                           FinanceGuard guard, UserNotifier notifier, AuditService audit, AppEnvironment env, Clock clock) {
        this.transfers = transfers;
        this.users = users;
        this.engine = engine;
        this.guard = guard;
        this.notifier = notifier;
        this.audit = audit;
        this.env = env;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Preview preview(Long senderId, String recipientCode, long amount) {
        User sender = users.findById(senderId).orElseThrow();
        User recipient = recipient(senderId, recipientCode);
        TransferPlan plan = engine.previewTransfer(sender, recipient.getId(), amount);
        var r = plan.result();
        return new Preview(recipient.getUserCode(), amount, r.fee(), 0, r.totalDebited(), amount, plan.senderType(),
                plan.version().getVersion(), r.p().stripTrailingZeros().toPlainString(), !r.refused(),
                r.refused() ? "INSUFFICIENT_BALANCE" : null, // motif générique : la condition SP n'est pas révélée
                engine.maxTransfer(sender));
    }

    /** Le PIN est vérifié par le contrôleur dans une transaction distincte avant cet appel. */
    @Transactional
    public Transfer execute(Long senderId, String idempotencyKey, String recipientCode, long amount) {
        var existing = transfers.findBySenderUserIdAndIdempotencyKey(senderId, idempotencyKey);
        if (existing.isPresent()) {
            BusinessException.requireSameRequest(existing.get().getAmount() == amount
                    && users.findByUserCode(recipientCode.trim().toUpperCase())
                            .map(u -> u.getId().equals(existing.get().getRecipientUserId())).orElse(false));
            return existing.get();
        }
        User sender = guard.requireEligible(senderId, false);
        User recipient = recipient(senderId, recipientCode);
        String reference = "TR-" + Hashing.alnumCode(12);
        TransferPlan plan;
        try {
            plan = engine.transfer(sender, recipient.getId(), reference, amount);
        } catch (BusinessException e) {
            if (!"TRANSFER_INSUFFICIENT_BALANCE".equals(e.getCode())) {
                throw e;
            }
            long max = engine.maxTransfer(sender); // montant possible, jamais le motif ni SP
            throw max > 0 ? e.withDetail("max", String.valueOf(max))
                    : BusinessException.unprocessable("TRANSFER_NOTHING_AVAILABLE", "Your balance does not allow any transfer for now");
        }
        var r = plan.result();
        Transfer t = transfers.save(new Transfer(reference, idempotencyKey, senderId, recipient.getId(), amount, r.fee(), r.cp(),
                plan.version().getId(), env.financial(), Instant.now(clock)));
        audit.log(senderId, "TRANSFER_EXECUTED", "Transfer", t.getId(), "MT=" + amount + " p=" + r.p() + "% debited="
                + r.totalDebited() + " CP=" + r.cp() + " to " + recipient.getUserCode());
        notifier.notifyAt("/app/wallet", senderId, "Transfert envoyé / Transfer sent", t.getReference() + " : " + r.totalDebited() + " FCFA débités.");
        notifier.notifyAt("/app/wallet", recipient.getId(), "Transfert reçu / Transfer received", t.getReference() + " : " + amount + " FCFA crédités.");
        return t;
    }

    @Transactional(readOnly = true)
    public Page<Transfer> mine(Long userId, Pageable pageable) {
        return transfers.findForUser(userId, pageable);
    }

    private User recipient(Long senderId, String code) {
        User r = users.findByUserCode(code.trim().toUpperCase())
                .filter(u -> u.getStatus() == User.Status.ACTIVE && u.getAccountType() != User.AccountType.STAFF)
                .orElseThrow(() -> BusinessException.notFound("RECIPIENT_NOT_FOUND", "No active user with this ID"));
        if (r.getId().equals(senderId)) {
            throw BusinessException.badRequest("RECIPIENT_IS_SELF", "You cannot transfer to yourself");
        }
        return r;
    }

}
