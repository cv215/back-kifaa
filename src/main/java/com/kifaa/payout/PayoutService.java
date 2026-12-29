package com.kifaa.payout;

import com.kifaa.finance.service.FinancialEngine;
import com.kifaa.finance.service.FinancialEngine.WithdrawalPlan;
import com.kifaa.identityaccess.domain.OtpChallenge.Channel;
import com.kifaa.identityaccess.domain.OtpChallenge.Purpose;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.service.OtpService;
import com.kifaa.notification.UserNotifier;
import com.kifaa.payment.provider.PaymentProviderAdapter;
import com.kifaa.payment.provider.PaymentProviderAdapter.Outcome;
import com.kifaa.payment.provider.PaymentProviderAdapter.ProviderEvent;
import com.kifaa.payment.provider.ProviderRegistry;
import com.kifaa.risk.FinanceGuard;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.crypto.DataEncryptionService;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Retraits : coordonnées vérifiées, réservation du montant, décaissement via prestataire, rapprochement. */
@Service
public class PayoutService {

    /** Moyens acceptés pour une coordonnée de retrait enregistrée (le prestataire doit aussi être configuré). */
    public static final java.util.Set<String> DESTINATION_METHODS =
            java.util.Set.of("MTN_MOMO", "ORANGE_MONEY", "BANK_TRANSFER", "CARD", "SANDBOX");

    /** Montant minimal d'un retrait, en FCFA. */
    public static final long MIN_AMOUNT = com.kifaa.finance.domain.FinancialFormulas.MIN_WITHDRAWAL;


    private final PayoutRepository payouts;
    private final PayoutDestinationRepository destinations;
    private final UserRepository users;
    private final OtpService otp;
    private final FinancialEngine engine;
    private final ProviderRegistry providers;
    private final FinanceGuard guard;
    private final DataEncryptionService crypto;
    private final UserNotifier notifier;
    private final AuditService audit;
    private final AppEnvironment env;
    private final Clock clock;
    private final UserProfileRepository profiles;

    public PayoutService(PayoutRepository payouts, PayoutDestinationRepository destinations, UserRepository users,
                         OtpService otp, FinancialEngine engine, ProviderRegistry providers,
                         FinanceGuard guard, DataEncryptionService crypto, UserNotifier notifier, AuditService audit,
                         AppEnvironment env, Clock clock, UserProfileRepository profiles) {
        this.profiles = profiles;
        this.payouts = payouts;
        this.destinations = destinations;
        this.users = users;
        this.otp = otp;
        this.engine = engine;
        this.providers = providers;
        this.guard = guard;
        this.crypto = crypto;
        this.notifier = notifier;
        this.audit = audit;
        this.env = env;
        this.clock = clock;
    }

    // ---------- Coordonnées ----------

    @Transactional(readOnly = true)
    public List<PayoutDestination> destinations(Long userId) {
        return destinations.findByUserIdAndDisabledAtIsNullOrderByCreatedAtDesc(userId);
    }

    /** Toute nouvelle destination déclenche une vérification OTP (contrôle de sécurité, CDC §15). */
    @Transactional
    public PayoutDestination addDestination(Long userId, String method, String holderName, String account) {
        if (!DESTINATION_METHODS.contains(method)) {
            throw BusinessException.badRequest("INVALID_METHOD", "Unknown method");
        }
        String clean = account.replaceAll("\\s", "");
        if (clean.length() < 6 || clean.length() > 40) {
            throw BusinessException.badRequest("INVALID_ACCOUNT", "Invalid account number");
        }
        Instant now = Instant.now(clock);
        String masked = "•••" + clean.substring(clean.length() - 4);
        PayoutDestination d = destinations.save(new PayoutDestination(userId, method, holderName.trim(),
                crypto.encrypt(clean), masked, now));
        User u = users.findById(userId).orElseThrow();
        otp.issue(u, Purpose.PAYOUT_DESTINATION, Channel.EMAIL, String.valueOf(d.getId()));
        audit.log(userId, "PAYOUT_DESTINATION_ADDED", "PayoutDestination", d.getId(), method + " " + masked);
        notifier.notify(userId, "Nouvelle coordonnée de retrait / New payout destination",
                "Une coordonnée " + method + " " + masked + " a été ajoutée. Si ce n'est pas vous, contactez le support.");
        return d;
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public PayoutDestination verifyDestination(Long userId, Long destinationId, String code) {
        PayoutDestination d = owned(userId, destinationId);
        otp.verify(users.findById(userId).orElseThrow(), Purpose.PAYOUT_DESTINATION, code, String.valueOf(destinationId));
        d.markVerified(Instant.now(clock));
        if (destinations(userId).stream().noneMatch(PayoutDestination::isPrimary)) {
            d.setPrimary(true);
        }
        audit.log(userId, "PAYOUT_DESTINATION_VERIFIED", "PayoutDestination", d.getId(), null);
        return d;
    }

    @Transactional
    public void setPrimary(Long userId, Long destinationId) {
        PayoutDestination d = owned(userId, destinationId);
        if (!d.usable()) {
            throw BusinessException.unprocessable("DESTINATION_NOT_VERIFIED", "Destination must be verified first");
        }
        destinations(userId).forEach(x -> x.setPrimary(x.getId().equals(destinationId)));
        audit.log(userId, "PAYOUT_DESTINATION_PRIMARY", "PayoutDestination", destinationId, null);
    }

    @Transactional
    public void disable(Long userId, Long destinationId) {
        owned(userId, destinationId).disable(Instant.now(clock));
        audit.log(userId, "PAYOUT_DESTINATION_DISABLED", "PayoutDestination", destinationId, null);
    }

    // ---------- Retrait ----------

    /**
     * Aperçu d'un retrait pour le client (aucun solde modifié) : montant saisi (débité du solde), commission KIFAA (taux
     * selon le type de compte), commission SasPay, montant reçu et solde après.
     */
    public record WithdrawalQuote(long amount, java.math.BigDecimal commissionRate, long commission, long providerFee,
                                  long realAmount, long debited, long balanceAfter, boolean allowed, String refusalReason,
                                  long maxAmount, long minAmount) {
    }

    @Transactional(readOnly = true)
    public WithdrawalQuote quote(Long userId, Long destinationId, long amount) {
        requireMinimum(amount);
        return quoteFor(userId, owned(userId, destinationId).getMethod(), amount);
    }

    private java.math.BigDecimal rateOf(Long userId) {
        return FinancialEngine.withdrawalRate(users.findById(userId).orElseThrow().getAccountType());
    }

    /** Commission SasPay sur le montant envoyé (MP - commission KIFAA). */
    private long feeFor(String method, long mp, java.math.BigDecimal rate) {
        return providerPayoutFee(method, engine.withdrawalSentAmount(mp, rate));
    }

    private WithdrawalQuote quoteFor(Long userId, String method, long amount) {
        java.math.BigDecimal rate = rateOf(userId);
        WithdrawalPlan plan = engine.previewWithdrawal(userId, amount, rate, feeFor(method, amount, rate));
        var r = plan.result();
        return new WithdrawalQuote(amount, rate, r.commission(), r.providerFee(), Math.max(0, r.received()), r.refused() ? 0 : amount,
                r.sdAfter(), !r.refused(), r.refused() ? r.refusalReason() : null, maxWithdrawal(userId, method, rate), MIN_AMOUNT);
    }

    /** Plus grand retrait possible maintenant par ce moyen ; 0 si aucun. */
    private long maxWithdrawal(Long userId, String method, java.math.BigDecimal rate) {
        return engine.maxWithdrawal(userId, MIN_AMOUNT, rate, sent -> providerPayoutFee(method, sent));
    }

    /** Refus de retrait avec, pour l'utilisateur, le montant qu'il peut retirer (jamais le motif ni SP). */
    private BusinessException withdrawalRefused(Long userId, String method) {
        long max = maxWithdrawal(userId, method, rateOf(userId));
        return max >= MIN_AMOUNT
                ? BusinessException.unprocessable("WITHDRAWAL_IMPOSSIBLE",
                        "Your available balance does not allow this withdrawal. Enter a lower amount.")
                        .withDetail("max", String.valueOf(max))
                : BusinessException.unprocessable("WITHDRAWAL_NOTHING_AVAILABLE",
                        "Your available balance does not allow any withdrawal for now.");
    }

    /**
     * Commission SasPay du décaissement, calculée au taux publié (réglable) :
     * Sans tarif connu, le retrait est refusé.
     */
    private long providerPayoutFee(String method, long amount) {
        return providers.forMethod(method).estimatePayoutFee(method, amount).orElseThrow(() ->
                BusinessException.unprocessable("PAYOUT_FEE_UNAVAILABLE", "The provider payout fee is not available"));
    }

    private static void requireMinimum(long amount) {
        if (amount < MIN_AMOUNT) {
            throw BusinessException.badRequest("PAYOUT_BELOW_MINIMUM", "Minimum payout amount is " + MIN_AMOUNT + " FCFA");
        }
    }

    /** Le PIN est vérifié par le contrôleur, dans une transaction distincte, avant cet appel. */
    @Transactional
    public Payout request(Long userId, String idempotencyKey, Long destinationId, long amount) {
        var existing = payouts.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            BusinessException.requireSameRequest(existing.get().getAmount() == amount
                    && destinationId.equals(existing.get().getDestinationId()));
            return existing.get(); // rejouer la requête ne crée pas un second retrait
        }
        requireMinimum(amount);
        guard.requireEligible(userId, false);
        PayoutDestination d = owned(userId, destinationId);
        if (!d.usable()) {
            throw BusinessException.unprocessable("DESTINATION_NOT_VERIFIED", "Destination must be verified first");
        }
        PaymentProviderAdapter provider = providers.forMethod(d.getMethod());
        java.math.BigDecimal rate = rateOf(userId);
        long providerFee = feeFor(d.getMethod(), amount, rate);
        Instant now = Instant.now(clock);
        // MP est débité du solde ; KIFAA garde sa commission ; SasPay reçoit MP - commission et y prélève la sienne.
        Payout p = payouts.save(new Payout("PO-" + Hashing.alnumCode(12), idempotencyKey, userId, destinationId, amount, providerFee,
                env.financial(), now));
        WithdrawalPlan plan;
        try {
            plan = engine.reserveWithdrawal(userId, p.getReference(), amount, rate, providerFee);
        } catch (BusinessException e) {
            throw "WITHDRAWAL_IMPOSSIBLE".equals(e.getCode()) ? withdrawalRefused(userId, d.getMethod()) : e;
        }
        p.applyEngine(plan.result().sentAmount(), plan.result().received(), amount, plan.result().commission(), plan.version().getId());
        PaymentProviderAdapter.InitResult init;
        try {
            init = provider.initiatePayout(new PaymentProviderAdapter.PayoutRequest(d.getMethod(), p.getReference(),
                    userId + "-" + idempotencyKey, plan.result().sentAmount(), crypto.decrypt(d.getAccountEncrypted()), d.getHolderName()));
        } catch (PaymentProviderAdapter.ProviderException e) {
            throw com.kifaa.payment.service.PaymentService.providerError(e); // annule aussi la réservation
        }
        p.sent(init.providerReference(), now);
        audit.log(userId, "PAYOUT_REQUESTED", "Payout", p.getId(), "MP=" + amount + " commission=" + plan.result().commission()
                + " sent=" + plan.result().sentAmount() + " providerFee=" + providerFee + " received=" + plan.result().received());
        return p;
    }

    // ---------- Retrait direct vers un numéro saisi, confirmé par un code envoyé par e-mail ----------

    /** Moyens acceptés pour un retrait direct (le prestataire doit aussi être configuré). */
    public static final java.util.Set<String> DIRECT_METHODS = java.util.Set.of("MTN_MOMO", "ORANGE_MONEY", "CARD");

    /** Numéro Mobile Money (8 à 15 chiffres, « + » facultatif) ou numéro de carte (12 à 19 chiffres), normalisé. */
    static String normalizeAccount(String method, String account) {
        if (!DIRECT_METHODS.contains(method)) {
            throw BusinessException.badRequest("INVALID_METHOD", "Unknown method");
        }
        String clean = account == null ? "" : account.replaceAll("[\\s.-]", "");
        if ("CARD".equals(method)) {
            if (!clean.matches("^[0-9]{12,19}$")) {
                throw BusinessException.badRequest("INVALID_ACCOUNT", "Invalid card number");
            }
            return clean;
        }
        if (!clean.matches("^\\+?[0-9]{8,15}$")) {
            throw BusinessException.badRequest("INVALID_ACCOUNT", "Invalid phone number");
        }
        return clean.startsWith("+") ? clean : "+" + clean;
    }

    /** Le code n'est valable que pour ce moyen, ce numéro et ce montant précis. */
    private static String directContext(String method, String account, long amount) {
        return "payout:" + Hashing.sha256Hex(method + "|" + account + "|" + amount);
    }

    private static String maskAccount(String account) {
        return "•••" + account.substring(account.length() - 4);
    }

    /** Montant écrit avec des espaces (jamais 6 chiffres collés, pour ne pas être pris pour le code dans l'e-mail). */
    private static String fcfa(long v) {
        return String.format(java.util.Locale.FRANCE, "%,d", v).replace(' ', ' ').replace(' ', ' ') + " FCFA";
    }

    @Transactional(readOnly = true)
    public WithdrawalQuote quoteForMethod(Long userId, String method, long amount) {
        requireMinimum(amount);
        if (!DIRECT_METHODS.contains(method)) {
            throw BusinessException.badRequest("INVALID_METHOD", "Unknown method");
        }
        return quoteFor(userId, method, amount);
    }

    /**
     * Étape 1 (PIN déjà vérifié par le contrôleur) : contrôle le retrait puis envoie par e-mail un code
     * lié au moyen, au numéro et au montant. Renvoie l'adresse e-mail masquée.
     */
    @Transactional
    public String sendDirectCode(Long userId, String method, String account, long amount) {
        requireMinimum(amount);
        User u = guard.requireEligible(userId, false);
        String clean = normalizeAccount(method, account);
        WithdrawalQuote q = quoteFor(userId, method, amount); // moyen couvert, règles actives, grille SasPay
        if (!q.allowed()) {
            throw withdrawalRefused(userId, method);
        }
        String label = switch (method) { case "MTN_MOMO" -> "MTN Mobile Money"; case "ORANGE_MONEY" -> "Orange Money"; default -> "carte"; };
        String detail = "Retrait demandé : " + fcfa(amount) + " vers " + label + " " + maskAccount(clean)
                + " (commission KIFAA " + fcfa(q.commission()) + ", commission SasPay " + fcfa(q.providerFee()) + ", montant reçu " + fcfa(q.realAmount()) + ", débité de votre solde "
                + fcfa(q.debited()) + "). Saisissez ce code dans KIFAA pour confirmer."
                + " Si vous n'êtes pas à l'origine de cette demande, ne communiquez pas ce code et changez votre mot de passe.";
        otp.issue(u, Purpose.PAYOUT_CONFIRMATION, Channel.EMAIL, directContext(method, clean, amount),
                "KIFAA - confirmation de retrait", detail);
        audit.log(userId, "PAYOUT_CODE_SENT", "User", userId, method + " " + maskAccount(clean) + " " + amount + " FCFA");
        return maskEmail(u.getEmail());
    }

    static String maskEmail(String email) {
        int at = email == null ? -1 : email.indexOf('@');
        return at <= 1 ? "***" + (at >= 0 ? email.substring(at) : "") : email.charAt(0) + "***" + email.substring(at);
    }

    @Transactional(readOnly = true)
    public java.util.Optional<Payout> findByIdempotency(Long userId, String idempotencyKey) {
        return payouts.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
    }

    /** Étape 2a : vérifie le code (transaction distincte : un essai erroné reste compté même si la suite échoue). */
    @Transactional(noRollbackFor = BusinessException.class)
    public void verifyDirectCode(Long userId, String method, String account, long amount, String code) {
        String clean = normalizeAccount(method, account);
        otp.verify(users.findById(userId).orElseThrow(), Purpose.PAYOUT_CONFIRMATION, code, directContext(method, clean, amount));
    }

    /** Étape 2b : le code a été vérifié ; le numéro est enregistré (ou réutilisé) comme coordonnée vérifiée puis le retrait est lancé. */
    @Transactional
    public Payout requestDirect(Long userId, String idempotencyKey, String method, String account, long amount, String holderName) {
        var existing = payouts.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            BusinessException.requireSameRequest(existing.get().getAmount() == amount);
            return existing.get();
        }
        String clean = normalizeAccount(method, account);
        String masked = maskAccount(clean);
        Instant now = Instant.now(clock);
        PayoutDestination d = destinations(userId).stream()
                .filter(x -> x.getMethod().equals(method) && x.getAccountMasked().equals(masked)
                        && clean.equals(crypto.decrypt(x.getAccountEncrypted())))
                .findFirst()
                .orElse(null);
        if (d == null) {
            String holder = holderName == null || holderName.isBlank()
                    ? profiles.findByUserId(userId).map(pr -> pr.displayName()).orElse("—")
                    : holderName.trim();
            d = destinations.save(new PayoutDestination(userId, method, holder, crypto.encrypt(clean), masked, now));
            audit.log(userId, "PAYOUT_DESTINATION_ADDED", "PayoutDestination", d.getId(), method + " " + masked + " (direct)");
        }
        if (!d.isVerified()) {
            d.markVerified(now); // confirmé par le code reçu par e-mail
        }
        return request(userId, idempotencyKey, d.getId(), amount);
    }

    /** Traitement d'une notification prestataire vérifiée concernant un retrait. */
    @Transactional
    public boolean handleProviderEvent(String providerCode, ProviderEvent ev) {
        Outcome outcome = ev.outcome();
        long amount = ev.amount();
        var opt = payouts.lockByProviderReference(ev.providerReference());
        if (opt.isEmpty() && ev.merchantReference() != null) { // réponse initiale perdue : seule notre référence est connue
            opt = payouts.lockByProviderReference(ev.merchantReference());
        }
        if (opt.isEmpty()) {
            return false;
        }
        Payout p = opt.get();
        if (!p.awaitingProvider()) {
            if (outcome == Outcome.SUCCEEDED && Payout.Status.FAILED.name().equals(p.getStatus())) {
                // Envoyé finalement par l'opérateur alors que le retrait avait été annulé et le solde rendu : jamais de
                // nouveau débit automatique (le solde a pu être dépensé), signalé à la finance pour rapprochement.
                audit.log(null, "PAYOUT_LATE_SUCCESS", "Payout", p.getId(), "event=" + ev.eventId() + " amount=" + amount);
            }
            return true; // déjà traité : idempotent
        }
        Instant now = Instant.now(clock);
        // Frais ajoutés par le prestataire (ADD_ON) : la notification porte le montant envoyé au bénéficiaire (MR), pas MP.
        long expected = "ADD_ON".equals(ev.feeMode()) && p.getRealAmount() != null ? p.getRealAmount() : p.sentToProvider();
        if (outcome == Outcome.UNKNOWN || amount != expected) {
            p.setStatus(Payout.Status.UNKNOWN, now); // jamais de relance aveugle : rapprochement manuel
            audit.log(null, "PAYOUT_UNCERTAIN", "Payout", p.getId(), "outcome=" + outcome + " amount=" + amount);
            return true;
        }
        if (outcome == Outcome.SUCCEEDED) {
            Long actualFee = ev.fee() != null ? ev.fee() : ev.netAmount() != null ? amount - ev.netAmount() : null;
            p.recordActualProviderFee(actualFee);
            if (p.getRuleVersionId() != null) {
                boolean mismatch = engine.settleWithdrawal(p.getUserId(), p.getReference(), p.getProviderReference(), providerCode,
                        p.sentToProvider(), p.getFee(), actualFee);
                if (mismatch) { // signalé pour rapprochement, jamais corrigé automatiquement
                    audit.log(null, "PAYOUT_FEE_MISMATCH", "Payout", p.getId(), "estimated=" + p.getFee() + " actual=" + actualFee);
                }
            } else { // retrait réservé avant le moteur financier : clôturé avec les écritures de l'époque
                engine.settleLegacyWithdrawal(p.getId(), p.getReference(), p.getUserId(), providerCode, p.getAmount());
            }
            p.setStatus(Payout.Status.CONFIRMED, now);
            notifier.notify(p.getUserId(), "Retrait effectué / Payout completed", p.getReference() + " : "
                    + (p.getRealAmount() != null ? p.getRealAmount() : p.getAmount()) + " FCFA");
        } else {
            if (p.getRuleVersionId() != null) {
                engine.reverseWithdrawal(p.getUserId(), p.getReference());
            } else { // retrait réservé avant le moteur financier : écriture de l'époque annulée telle quelle
                engine.reverseLegacyWithdrawal(p.getId());
            }
            p.setStatus(Payout.Status.FAILED, now);
            p.setFailureReason(ev.reason() != null ? ev.reason()
                    : providers.forCode(providerCode).failureReason(p.getProviderReference()).orElse(null));
            notifier.notify(p.getUserId(), "Retrait échoué / Payout failed",
                    p.getReference() + (p.getFailureReason() == null ? "" : " : motif / reason : " + p.getFailureReason())
                            + ". Le montant débité a été recrédité sur votre solde disponible.");
        }
        audit.log(null, "PAYOUT_" + p.getStatus(), "Payout", p.getId(), p.getFailureReason());
        return true;
    }

    @Transactional(readOnly = true)
    public Page<Payout> mine(Long userId, Pageable pageable) {
        return payouts.findByUserIdOrderByCreatedAtDesc(userId, pageable);
    }

    @Transactional(readOnly = true)
    public Payout ownedPayout(Long userId, String reference) {
        return payouts.findByReference(reference).filter(p -> p.getUserId().equals(userId))
                .orElseThrow(() -> BusinessException.notFound("PAYOUT_NOT_FOUND", "Not found"));
    }

    private PayoutDestination owned(Long userId, Long id) {
        return destinations.findById(id).filter(d -> d.getUserId().equals(userId) && d.getDisabledAt() == null)
                .orElseThrow(() -> BusinessException.notFound("DESTINATION_NOT_FOUND", "Not found"));
    }
}
