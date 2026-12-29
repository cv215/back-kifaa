package com.kifaa.payment.service;

import com.kifaa.finance.service.FinancialEngine;
import com.kifaa.finance.service.FinancialRuleService;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.ledger.domain.AccountKind;
import com.kifaa.ledger.domain.JournalDraft;
import com.kifaa.ledger.service.LedgerService;
import com.kifaa.notification.UserNotifier;
import com.kifaa.payment.domain.Payment;
import com.kifaa.payment.domain.PaymentWebhookEvent;
import com.kifaa.payment.provider.PaymentProviderAdapter;
import com.kifaa.payment.provider.PaymentProviderAdapter.Outcome;
import com.kifaa.payment.provider.PaymentProviderAdapter.ProviderEvent;
import com.kifaa.payment.provider.ProviderRegistry;
import com.kifaa.payment.provider.SandboxPaymentProvider;
import com.kifaa.payment.repository.PaymentRepository;
import com.kifaa.payment.repository.PaymentWebhookEventRepository;
import com.kifaa.payout.Payout;
import com.kifaa.payout.PayoutService;
import com.kifaa.risk.FinanceGuard;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.domain.TransactionStatus;
import com.kifaa.transaction.service.TransactionService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Dépôts et paiements de transactions.
 * Règle cardinale : un paiement n'est confirmé QUE par une notification du prestataire dont la signature
 * a été vérifiée côté serveur. Aucune capture d'écran, aucune déclaration de l'utilisateur ne suffit.
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final PaymentRepository payments;
    private final PaymentWebhookEventRepository webhookEvents;
    private final ProviderRegistry providers;
    private final SandboxPaymentProvider sandbox;
    private final FinancialEngine engine;
    private final FinancialRuleService rules;
    private final LedgerService ledger;
    private final TransactionService transactions;
    private final PayoutService payouts;
    private final FinanceGuard guard;
    private final UserNotifier notifier;
    private final AuditService audit;
    private final AppEnvironment env;
    private final Clock clock;
    private final UserProfileRepository profiles;

    public PaymentService(PaymentRepository payments, PaymentWebhookEventRepository webhookEvents,
                          ProviderRegistry providers, SandboxPaymentProvider sandbox, FinancialEngine engine, FinancialRuleService rules,
                          LedgerService ledger, TransactionService transactions, PayoutService payouts,
                          FinanceGuard guard, UserNotifier notifier, AuditService audit, AppEnvironment env, Clock clock,
                          UserProfileRepository profiles) {
        this.profiles = profiles;
        this.payments = payments;
        this.webhookEvents = webhookEvents;
        this.providers = providers;
        this.sandbox = sandbox;
        this.engine = engine;
        this.rules = rules;
        this.ledger = ledger;
        this.transactions = transactions;
        this.payouts = payouts;
        this.guard = guard;
        this.notifier = notifier;
        this.audit = audit;
        this.env = env;
        this.clock = clock;
    }

    public record Initiated(Payment payment, String instructions, String ussdCode) {
    }

    /** Montant minimal d'un dépôt, en FCFA (décision du 8 décembre 2026). */
    public static final long MIN_DEPOSIT = 1_000;

    /** Fenêtre pendant laquelle un dépôt identique en attente est réutilisé au lieu d'en créer un second. */
    static final java.time.Duration DUPLICATE_WINDOW = java.time.Duration.ofMinutes(10);

    private static void requireDepositMinimum(long amount) {
        if (amount < MIN_DEPOSIT) {
            throw BusinessException.badRequest("DEPOSIT_BELOW_MINIMUM", "Minimum deposit amount is " + MIN_DEPOSIT + " FCFA");
        }
    }

    /**
     * Dépôt (moteur financier) : le client paie exactement le montant saisi ; à la confirmation de SasPay, SD reçoit ce
     * montant et SP le montant réellement reçu après commission SasPay (lue dans la notification) ; CP = 0.
     * Refusé tant qu'aucune version des règles financières n'a été approuvée et activée par le Super Admin.
     */
    @Transactional
    public Initiated deposit(Long userId, String idempotencyKey, long amount, String method, String payerPhone) {
        var existing = payments.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            BusinessException.requireSameRequest(existing.get().getTransactionId() == null && existing.get().getAmount() == amount);
            return new Initiated(existing.get(), null, null);
        }
        requireDepositMinimum(amount);
        // Connexion coupée, double clic, page rechargée : la même demande renvoyée avec une autre clé ne crée pas un
        // second débit. Tant qu'un dépôt identique attend la validation du client, c'est lui qui est renvoyé.
        // Verrou sur le compte du client : deux demandes simultanées sont traitées l'une après l'autre.
        ledger.lockedUserBalance(userId, AccountKind.USER_AVAILABLE);
        var duplicate = payments.recentPendingDeposits(userId, amount, method, Instant.now(clock).minus(DUPLICATE_WINDOW));
        if (!duplicate.isEmpty()) {
            Payment d = duplicate.get(0);
            audit.log(userId, "DEPOSIT_DUPLICATE_PREVENTED", "Payment", d.getId(), "amount=" + amount + " method=" + method);
            return new Initiated(d, null, null);
        }
        User u = guard.requireEligibleForDeposit(userId);   // dépôt : ni documents ni photo exigés
        PaymentProviderAdapter provider = providers.forMethod(method);
        rules.requireActive();
        return start(u, idempotencyKey, Payment.Purpose.DEPOSIT, null, provider, method, amount, 0, 0, payerPhone);
    }

    /** Paiement du total client d'une transaction acceptée par les deux parties. */
    @Transactional
    public Initiated payTransaction(Long userId, String idempotencyKey, Long txId, String method, String payerPhone) {
        var existing = payments.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            BusinessException.requireSameRequest(txId.equals(existing.get().getTransactionId()));
            return new Initiated(existing.get(), null, null);
        }
        Transaction tx = transactions.lockAsPartyForPayment(userId, txId);
        if (!tx.isClient(userId)) {
            throw BusinessException.forbidden("CLIENT_ONLY", "Only the client pays the transaction");
        }
        if (tx.getStatus() != TransactionStatus.AWAITING_PAYMENT) {
            throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Transaction is not awaiting payment");
        }
        boolean pendingExists = payments.findByTransactionIdOrderByCreatedAtDesc(txId).stream().anyMatch(Payment::isPending);
        if (pendingExists) {
            throw BusinessException.conflict("PAYMENT_ALREADY_PENDING", "A payment is already in progress for this transaction");
        }
        User u = guard.requireEligible(userId, false);
        PaymentProviderAdapter provider = providers.forMethod(method);
        long total = transactions.currentTerms(tx).getClientTotal();
        return start(u, idempotencyKey, Payment.Purpose.TRANSACTION_PAYMENT, txId, provider, method, total, 0, 0, payerPhone);
    }

    private Initiated start(User u, String key, Payment.Purpose purpose, Long txId, PaymentProviderAdapter provider,
                            String method, long amount, long fee, long providerCost, String payerPhone) {
        Instant now = Instant.now(clock);
        Payment draft = new Payment("PAY-" + Hashing.alnumCode(12), key, u.getId(), purpose, txId,
                provider.code(), method, amount, fee, env.financial(), now);
        draft.absorbProviderCost(providerCost);
        Payment p = payments.save(draft);
        var profile = profiles.findByUserId(u.getId())
                .orElseThrow(() -> BusinessException.unprocessable("PROFILE_REQUIRED", "User profile is required to pay"));
        String phone = payerPhone == null || payerPhone.isBlank() ? u.getPhone() : AuthService.normalizePhone(payerPhone);
        var payer = new PaymentProviderAdapter.Payer(phone, u.getEmail(), profile.getFirstName(), profile.getLastName());
        PaymentProviderAdapter.InitResult init;
        try {
            // Clé stable par utilisateur et par demande : rejouer la même demande ne crée pas un second débit.
            init = provider.initiateCollection(new PaymentProviderAdapter.CollectionRequest(method, p.getReference(),
                    u.getId() + "-" + key, p.expectedTotal(), payer));
        } catch (PaymentProviderAdapter.ProviderException e) {
            throw providerError(e);
        }
        p.attachProviderReference(init.providerReference(), init.checkoutUrl(), now);
        audit.log(u.getId(), "PAYMENT_INITIATED", "Payment", p.getId(), purpose + " " + amount + "+" + fee + (providerCost > 0 ? " providerCost=" + providerCost : ""));
        return new Initiated(p, init.instructions(), init.ussdCode());
    }

    /** L'exception annule la transaction locale : aucun paiement n'est enregistré, le client peut rejouer sa demande. */
    public static BusinessException providerError(PaymentProviderAdapter.ProviderException e) {
        if (e.refused()) {
            BusinessException b = BusinessException.unprocessable("PROVIDER_REFUSED", "The payment provider refused the request: " + e.getMessage());
            return e.reason() == null ? b : b.withDetail("reason", e.reason());
        }
        return new BusinessException("PROVIDER_UNAVAILABLE", HttpStatus.BAD_GATEWAY,
                "Payment provider unavailable; retry with the same Idempotency-Key");
    }

    // ---------- Notifications prestataires ----------

    @Transactional
    public void handleWebhook(String providerCode, Map<String, String> headers, String rawBody) {
        PaymentProviderAdapter provider = providers.forCode(providerCode);
        ProviderEvent ev;
        try {
            ev = provider.verifyAndParse(headers, rawBody);
        } catch (PaymentProviderAdapter.InvalidSignatureException e) {
            audit.logIndependent(null, "WEBHOOK_SIGNATURE_INVALID", "Provider", providerCode, null);
            throw new BusinessException("INVALID_SIGNATURE", HttpStatus.UNAUTHORIZED, "Invalid signature");
        }
        applyProviderEvent(providerCode, ev, rawBody);
    }

    /**
     * Statut final obtenu en interrogeant le prestataire (PaymentStatusJob) : MÊME traitement qu'une notification signée,
     * avec le même identifiant d'événement, donc jamais appliqué deux fois si la notification arrive aussi.
     */
    @Transactional
    public void applyVerifiedStatus(String providerCode, ProviderEvent ev, String source) {
        applyProviderEvent(providerCode, ev, source);
    }

    private void applyProviderEvent(String providerCode, ProviderEvent ev, String rawBody) {
        if (webhookEvents.existsByProviderCodeAndEventId(providerCode, ev.eventId())) {
            // Notification déjà reçue : aucun second traitement. Exception : un succès reçu alors que le paiement était
            // déjà classé FAILED avait été écarté sans crédit ; il est rejoué (succès tardif, jamais crédité deux fois).
            if (ev.outcome() == Outcome.SUCCEEDED) {
                payments.lockByProviderReference(providerCode, ev.providerReference())
                        .filter(p -> Payment.Status.FAILED.name().equals(p.getStatus()))
                        .ifPresent(p -> applyToPayment(p, providerCode, ev, Instant.now(clock)));
            }
            return;
        }
        Instant now = Instant.now(clock);
        PaymentWebhookEvent stored = webhookEvents.save(new PaymentWebhookEvent(providerCode, ev.eventId(), rawBody, true, now));
        if (ev.outcome() == Outcome.PENDING) {
            stored.processed(now); // notification informative : journalisée, sans effet financier
            return;
        }

        var payment = payments.lockByProviderReference(providerCode, ev.providerReference());
        if (payment.isPresent()) {
            applyToPayment(payment.get(), providerCode, ev, now);
        } else if (!payouts.handleProviderEvent(providerCode, ev)) {
            audit.log(null, "WEBHOOK_UNMATCHED", "Provider", providerCode, ev.providerReference());
        }
        stored.processed(now);
    }

    private void applyToPayment(Payment p, String providerCode, ProviderEvent ev, Instant now) {
        // Succès tardif : SasPay a d'abord signalé un échec (délai de confirmation dépassé chez l'opérateur, par exemple),
        // puis l'argent est bien arrivé. L'argent reçu doit être crédité : le paiement est rouvert et confirmé ci-dessous,
        // par le même chemin et avec la même clé d'écriture comptable (« payment:<référence> ») : jamais crédité deux fois.
        boolean lateSuccess = Payment.Status.FAILED.name().equals(p.getStatus()) && ev.outcome() == Outcome.SUCCEEDED;
        if (!p.isPending() && !lateSuccess) {
            if (ev.outcome() != Outcome.FAILED) {
                log.info("Payment {} already {}: provider event {} ignored", p.getReference(), p.getStatus(), ev.eventId());
            }
            return; // déjà finalisé
        }
        if (lateSuccess) {
            log.warn("Payment {}: SUCCESS received after FAILED, reopening to credit the user", p.getReference());
            audit.log(null, "PAYMENT_LATE_SUCCESS", "Payment", p.getId(), "event=" + ev.eventId() + " previousReason=" + p.getFailureReason());
            p.setFailureReason(null);
        }
        if (ev.outcome() == Outcome.UNKNOWN || ev.amount() != p.expectedTotal()) {
            // résultat incertain ou montant incohérent : aucun crédit, rapprochement manuel, pas de relance aveugle
            p.setStatus(Payment.Status.UNKNOWN, now);
            audit.log(null, "PAYMENT_UNCERTAIN", "Payment", p.getId(), "outcome=" + ev.outcome() + " amount=" + ev.amount());
            return;
        }
        if (ev.outcome() == Outcome.FAILED) {
            p.setStatus(Payment.Status.FAILED, now);
            String reason = ev.reason() != null ? ev.reason()
                    : providers.forCode(providerCode).failureReason(p.getProviderReference()).orElse(null);
            p.setFailureReason(reason);
            audit.log(null, "PAYMENT_FAILED", "Payment", p.getId(), reason);
            notifier.notify(p.getUserId(), "Paiement échoué / Payment failed",
                    p.getReference() + (reason == null ? "" : " : " + reason));
            return;
        }
        // Montant réellement reçu après commission SasPay : lu dans la notification, jamais estimé.
        Long net = netReceived(p, ev);
        if (net == null) {
            p.setStatus(Payment.Status.UNKNOWN, now);
            audit.log(null, "PAYMENT_UNCERTAIN", "Payment", p.getId(), "provider fee missing or incoherent: fee=" + ev.fee()
                    + " net=" + ev.netAmount() + " charged=" + ev.charged() + " mode=" + ev.feeMode());
            return;
        }
        long providerFee = p.expectedTotal() - net;
        p.recordProviderCost(providerFee);
        p.setStatus(Payment.Status.CONFIRMED, now);
        audit.log(null, "PAYMENT_CONFIRMED", "Payment", p.getId(), "provider=" + providerCode + " providerFee=" + providerFee);
        if (Payment.Purpose.DEPOSIT.name().equals(p.getPurpose())) {
            engine.deposit(p.getUserId(), p.getReference(), p.getProviderReference(), providerCode, p.getAmount(),
                    p.expectedTotal(), net, p.getFee());
            notifier.notify(p.getUserId(), "Dépôt confirmé / Deposit confirmed", p.getAmount() + " FCFA");
            return;
        }
        Transaction tx = transactions.getAsParty(p.getUserId(), p.getTransactionId(), true);
        if (tx.getStatus() == TransactionStatus.AWAITING_PAYMENT) {
            transactions.markFunded(tx.getId(), providerCode, p.getReference());
            engine.transactionPaymentFee(p.getUserId(), p.getReference(), p.getProviderReference(), providerCode, p.getAmount(), providerFee);
        } else {
            // Transaction annulée/modifiée entre-temps : les fonds reçus restent au client, comme un dépôt (SD et SP).
            engine.deposit(p.getUserId(), p.getReference(), p.getProviderReference(), providerCode, p.getAmount(),
                    p.expectedTotal(), net, 0);
            audit.log(null, "PAYMENT_UNAPPLIED", "Payment", p.getId(), "tx status=" + tx.getStatus());
        }
    }

    /**
     * Montant net reçu par KIFAA, d'après la notification : net_amount, ou montant - commission. Null si l'agrégateur ne
     * le communique pas ou si les montants sont incohérents (le payeur aurait payé plus que le montant affiché : mode ADD_ON).
     */
    static Long netReceived(Payment p, ProviderEvent ev) {
        long total = p.expectedTotal();
        Long net = ev.netAmount() != null ? ev.netAmount() : ev.fee() != null ? total - ev.fee() : null;
        if (net == null || net < 0 || net > total) {
            return null;
        }
        if (ev.fee() != null && ev.fee() != total - net) {
            return null;
        }
        if (ev.charged() != null && ev.charged() != total) {
            return null;
        }
        return net;
    }

    /**
     * Rapprochement à la demande (finance) : interroge le prestataire sur l'état RÉEL de l'opération et l'applique.
     * Rien n'est crédité sur simple déclaration : seul un statut final renvoyé par le prestataire a un effet. Contrairement
     * au filet automatique, un événement déjà reçu est réévalué (le paiement a pu être classé UNKNOWN ou FAILED à tort) ;
     * le statut du paiement et la clé comptable empêchent tout double crédit.
     */
    @Transactional
    public Payment reverify(Long actorId, String reference) {
        Payment found = payments.findByReference(reference)
                .orElseThrow(() -> BusinessException.notFound("PAYMENT_NOT_FOUND", "Not found"));
        if (found.getProviderReference() == null) {
            throw BusinessException.unprocessable("NO_PROVIDER_REFERENCE", "This payment never reached the provider");
        }
        String code = found.getProviderCode();
        ProviderEvent ev;
        try {
            ev = providers.forCode(code).checkStatus(PaymentProviderAdapter.Kind.COLLECTION, found.getProviderReference())
                    .orElse(null);
        } catch (PaymentProviderAdapter.RateLimitedException e) {
            throw new BusinessException("PROVIDER_RATE_LIMITED", HttpStatus.TOO_MANY_REQUESTS, "Provider busy, retry in a minute");
        }
        audit.log(actorId, "PAYMENT_REVERIFIED", "Payment", found.getId(),
                "status=" + found.getStatus() + " provider=" + (ev == null ? "PENDING_OR_UNREACHABLE" : ev.outcome()));
        if (ev == null) {
            return found;
        }
        Instant now = Instant.now(clock);
        if (!webhookEvents.existsByProviderCodeAndEventId(code, ev.eventId())) {
            webhookEvents.save(new PaymentWebhookEvent(code, ev.eventId(),
                    "{\"source\":\"admin-reverify\",\"id\":\"" + found.getProviderReference() + "\"}", true, now)).processed(now);
        }
        Payment p = payments.lockByProviderReference(code, found.getProviderReference()).orElse(found);
        applyToPayment(p, code, ev, now);
        return p;
    }

    /**
     * Rattachement (finance) : l'argent est arrivé chez SasPay sous une autre transaction que celle connue de KIFAA. La
     * transaction SasPay a déjà été relue chez SasPay (réussie, entrante) par l'appelant ; elle est rattachée au paiement
     * puis appliquée par le chemin habituel. Refusé si le montant diffère, si le paiement est déjà confirmé ou si cette
     * transaction SasPay est déjà rattachée à un autre paiement (contrainte d'unicité en base, en plus de ce contrôle).
     */
    @Transactional
    public Payment attachProviderTransaction(Long actorId, String reference, ProviderEvent ev) {
        Payment p = payments.findByReference(reference)
                .orElseThrow(() -> BusinessException.notFound("PAYMENT_NOT_FOUND", "Not found"));
        String code = p.getProviderCode();
        if (Payment.Status.CONFIRMED.name().equals(p.getStatus())) {
            throw BusinessException.conflict("PAYMENT_ALREADY_CONFIRMED", "This payment is already confirmed");
        }
        if (ev.outcome() != Outcome.SUCCEEDED) {
            throw BusinessException.unprocessable("PROVIDER_NOT_SUCCESS", "The provider does not report this transaction as successful");
        }
        if (ev.amount() != p.expectedTotal()) {
            throw BusinessException.unprocessable("AMOUNT_MISMATCH", "Provider amount " + ev.amount() + " differs from " + p.expectedTotal());
        }
        var other = payments.lockByProviderReference(code, ev.providerReference());
        if (other.isPresent() && !other.get().getId().equals(p.getId())) {
            throw BusinessException.conflict("PROVIDER_TX_ALREADY_ATTACHED",
                    "This provider transaction already belongs to payment " + other.get().getReference());
        }
        Instant now = Instant.now(clock);
        audit.log(actorId, "PAYMENT_ATTACHED", "Payment", p.getId(),
                "from=" + p.getProviderReference() + " to=" + ev.providerReference() + " status=" + p.getStatus());
        p.attachProviderReference(ev.providerReference(), now);
        if (!webhookEvents.existsByProviderCodeAndEventId(code, ev.eventId())) {
            webhookEvents.save(new PaymentWebhookEvent(code, ev.eventId(),
                    "{\"source\":\"admin-attach\",\"payment\":\"" + reference + "\"}", true, now)).processed(now);
        }
        applyToPayment(p, code, ev, now);
        return p;
    }

    // ---------- Simulation (SANDBOX uniquement) ----------

    /** Produit une notification signée et la fait passer par EXACTEMENT le même chemin qu'un webhook réel. */
    @Transactional
    public void simulate(Long userId, String reference, Outcome outcome) {
        if (!env.isSandbox()) {
            throw BusinessException.forbidden("SANDBOX_DISABLED", "Simulation is only available in SANDBOX environment");
        }
        String providerRef;
        long amount;
        var payment = payments.findByReference(reference);
        if (payment.isPresent()) {
            if (!payment.get().getUserId().equals(userId)) {
                throw BusinessException.notFound("PAYMENT_NOT_FOUND", "Not found");
            }
            if (!SandboxPaymentProvider.CODE.equals(payment.get().getProviderCode())) {
                throw BusinessException.unprocessable("NOT_SIMULATED",
                        "This payment goes through a real provider test environment: answer on the phone instead");
            }
            providerRef = payment.get().getProviderReference();
            amount = payment.get().expectedTotal();
        } else {
            Payout po = payouts.ownedPayout(userId, reference);
            if (po.getProviderReference() == null || !po.getProviderReference().startsWith("SBXP-")) {
                throw BusinessException.unprocessable("NOT_SIMULATED", "This payout was not created by the simulator");
            }
            providerRef = po.getProviderReference();
            amount = po.sentToProvider();
        }
        String[] body = new String[1];
        Map<String, String> headers = sandbox.signedEvent(providerRef, outcome, amount, body);
        handleWebhook(SandboxPaymentProvider.CODE, headers, body[0]);
    }

    // ---------- Lecture ----------

    @Transactional(readOnly = true)
    public Page<Payment> mine(Long userId, Pageable pageable) {
        return payments.findByUserIdOrderByCreatedAtDesc(userId, pageable);
    }

    @Transactional(readOnly = true)
    public List<Payment> needingReconciliation() {
        return payments.findByStatusInOrderByCreatedAtAsc(List.of(Payment.Status.PENDING.name(), Payment.Status.UNKNOWN.name()));
    }

    /** Paiements échoués des 7 derniers jours (rapprochement : un succès tardif chez le prestataire reste possible). */
    @Transactional(readOnly = true)
    public List<Payment> recentlyFailed() {
        Instant now = Instant.now(clock);
        return payments.findByStatusAndCreatedAtAfterOrderByCreatedAtDesc(Payment.Status.FAILED.name(),
                now.minus(java.time.Duration.ofDays(7)));
    }

    /** Contrôle d'un dépôt avant envoi : minimum, moyen couvert et règles financières actives. Le client paie le montant. */
    @Transactional(readOnly = true)
    public void checkDeposit(String method, long amount) {
        requireDepositMinimum(amount);
        providers.forMethod(method);
        rules.requireActive();
    }

    public List<String> availableMethods() {
        return providers.availableMethods();
    }
}
