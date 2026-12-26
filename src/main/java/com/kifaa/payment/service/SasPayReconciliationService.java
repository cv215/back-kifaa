package com.kifaa.payment.service;

import com.kifaa.payment.domain.Payment;
import com.kifaa.payment.provider.PaymentProviderAdapter.Outcome;
import com.kifaa.payment.provider.SasPayPaymentProvider;
import com.kifaa.payment.provider.SasPayPaymentProvider.ReceivedTransaction;
import com.kifaa.payment.repository.PaymentRepository;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Rapprochement à partir de ce que SasPay a RÉELLEMENT encaissé (GET /transactions/?status=SUCCESS&flow_direction=INBOUND).
 *
 * - Balayage automatique : tout encaissement réussi dont l'identifiant correspond à un paiement KIFAA non confirmé est
 *   appliqué (le compte est crédité), même si KIFAA l'avait classé FAILED ou UNKNOWN.
 * - Encaissements sans paiement KIFAA correspondant : listés pour la finance avec les paiements candidats (même montant,
 *   créés dans les 24 h précédentes) ; le rattachement relit la transaction chez SasPay avant tout crédit.
 */
@Service
public class SasPayReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(SasPayReconciliationService.class);
    static final Duration SWEEP_WINDOW = Duration.ofHours(72);
    static final Duration LIST_WINDOW = Duration.ofDays(7);
    static final Duration CANDIDATE_BEFORE = Duration.ofHours(24);
    static final Duration CANDIDATE_AFTER = Duration.ofHours(1);

    private final SasPayPaymentProvider saspay;
    private final PaymentRepository payments;
    private final PaymentService service;
    private final Clock clock;

    public SasPayReconciliationService(SasPayPaymentProvider saspay, PaymentRepository payments, PaymentService service,
                                       Clock clock) {
        this.saspay = saspay;
        this.payments = payments;
        this.service = service;
        this.clock = clock;
    }

    /** Applique les encaissements réussis rattachés à un paiement KIFAA ; renvoie le nombre d'encaissements orphelins. */
    public int sweep() {
        if (!saspay.enabled()) {
            return 0;
        }
        int orphans = 0;
        for (ReceivedTransaction t : saspay.receivedSince(Instant.now(clock).minus(SWEEP_WINDOW))) {
            if (!payments.existsByProviderCodeAndProviderReference(SasPayPaymentProvider.CODE, t.id())) {
                orphans++;
                continue;
            }
            try {
                service.applyVerifiedStatus(SasPayPaymentProvider.CODE, t.event(),
                        "{\"source\":\"saspay-list\",\"id\":\"" + t.id() + "\"}");
            } catch (RuntimeException e) {
                log.warn("SasPay sweep: transaction {} not applied: {}", t.id(), e.toString());
            }
        }
        if (orphans > 0) {
            log.warn("SasPay sweep: {} successful SasPay collection(s) without a KIFAA payment, see admin reconciliation", orphans);
        }
        return orphans;
    }

    /** Encaissements réussis des 7 derniers jours sans paiement KIFAA, avec les paiements candidats. */
    public List<Map<String, Object>> unmatched() {
        if (!saspay.enabled()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (ReceivedTransaction t : saspay.receivedSince(Instant.now(clock).minus(LIST_WINDOW))) {
            if (payments.existsByProviderCodeAndProviderReference(SasPayPaymentProvider.CODE, t.id())) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.id());
            m.put("reference", t.reference());
            m.put("amount", t.amount());
            m.put("phone", maskPhone(t.phone()));
            m.put("type", t.transactionType());
            m.put("createdAt", t.createdAt());
            m.put("candidates", t.createdAt() == null ? List.of() : candidates(t));
            out.add(m);
        }
        return out;
    }

    private List<Map<String, Object>> candidates(ReceivedTransaction t) {
        List<Map<String, Object>> c = new ArrayList<>();
        for (Payment p : payments.unconfirmedBetween(SasPayPaymentProvider.CODE, t.createdAt().minus(CANDIDATE_BEFORE),
                t.createdAt().plus(CANDIDATE_AFTER))) {
            if (p.expectedTotal() != t.amount()) {
                continue;
            }
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("reference", p.getReference());
            v.put("userId", p.getUserId());
            v.put("purpose", p.getPurpose());
            v.put("status", p.getStatus());
            v.put("createdAt", p.getCreatedAt());
            c.add(v);
        }
        return c;
    }

    /** Rattache la transaction SasPay au paiement après l'avoir relue chez SasPay (réussie, entrante), puis crédite. */
    public Payment attach(Long actorId, String paymentReference, String saspayTransactionId) {
        ReceivedTransaction t = saspay.receivedTransaction(saspayTransactionId)
                .orElseThrow(() -> new BusinessException("PROVIDER_TX_NOT_SUCCESS", HttpStatus.UNPROCESSABLE_ENTITY,
                        "SasPay does not report this transaction as a successful collection"));
        if (t.event().outcome() != Outcome.SUCCEEDED) {
            throw BusinessException.unprocessable("PROVIDER_TX_NOT_SUCCESS", "SasPay does not report this transaction as successful");
        }
        return service.attachProviderTransaction(actorId, paymentReference, t.event());
    }

    static String maskPhone(String phone) {
        if (phone == null || phone.length() < 4) {
            return phone;
        }
        return "•••" + phone.substring(phone.length() - 4);
    }
}
