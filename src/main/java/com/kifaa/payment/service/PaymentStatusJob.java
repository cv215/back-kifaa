package com.kifaa.payment.service;

import com.kifaa.payment.domain.Payment;
import com.kifaa.payment.provider.PaymentProviderAdapter.Kind;
import com.kifaa.payment.provider.PaymentProviderAdapter.ProviderEvent;
import com.kifaa.payment.provider.PaymentProviderAdapter.RateLimitedException;
import com.kifaa.payment.provider.NotchPayPaymentProvider;
import com.kifaa.payment.repository.PaymentRepository;
import com.kifaa.payout.Payout;
import com.kifaa.payout.PayoutRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Filet de sécurité des notifications Notch Pay : si un webhook se perd (panne réseau, site indisponible, webhook mal
 * configuré), les dépôts, paiements et retraits restés en attente sont revérifiés auprès de Notch Pay
 * (GET /payments/{reference}, GET /transfers/{reference}). Seul un statut final (complete, failed, canceled, expired) est appliqué,
 * par le même chemin qu'une notification signée et avec le même identifiant d'événement : une opération n'est jamais
 * traitée deux fois. Un statut PENDING ne déclenche rien.
 *
 * Fenêtre : opérations créées il y a plus de 2 minutes (laisser le temps au client de valider sur son téléphone et au
 * webhook d'arriver) et moins de 72 heures (au-delà : rapprochement manuel par la finance).
 * Débit : au plus 40 vérifications par passage, toutes les 2 minutes ;
 * arrêt immédiat du passage sur une réponse 429.
 */
@Component
public class PaymentStatusJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentStatusJob.class);
    static final Duration MIN_AGE = Duration.ofMinutes(2);
    static final Duration MAX_AGE = Duration.ofHours(72);
    static final int BATCH = 40;

    private final NotchPayPaymentProvider notchpay;
    private final PaymentRepository payments;
    private final PayoutRepository payouts;
    private final PaymentService service;
    private final Clock clock;

    public PaymentStatusJob(NotchPayPaymentProvider notchpay, PaymentRepository payments, PayoutRepository payouts,
                            PaymentService service, Clock clock) {
        this.notchpay = notchpay;
        this.payments = payments;
        this.payouts = payouts;
        this.service = service;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "${kifaa.payments.status-check-initial-ms:60000}",
            fixedDelayString = "${kifaa.payments.status-check-ms:120000}")
    public void run() {
        if (!notchpay.enabled()) {
            return;
        }
        Instant now = Instant.now(clock);
        Instant from = now.minus(MAX_AGE);
        Instant to = now.minus(MIN_AGE);
        int budget = BATCH;
        int applied = 0;
        try {
            for (Payment p : payments.pendingAtProvider(NotchPayPaymentProvider.CODE, from, to, PageRequest.of(0, budget))) {
                budget--;
                applied += check(Kind.COLLECTION, p.getProviderReference(), "Payment " + p.getReference());
            }
            if (budget > 0) {
                for (Payout p : payouts.sentAwaitingProvider(from, to, PageRequest.of(0, budget))) {
                    applied += check(Kind.PAYOUT, p.getProviderReference(), "Payout " + p.getReference());
                }
            }
        } catch (RateLimitedException e) {
            log.warn("Notch Pay status check paused: rate limit reached (429), next pass in 2 minutes");
        }
        if (applied > 0) {
            log.info("Notch Pay status check: {} operation(s) finalised from verify", applied);
        }
    }

    private int check(Kind kind, String providerReference, String label) {
        Optional<ProviderEvent> ev = notchpay.checkStatus(kind, providerReference);
        if (ev.isEmpty()) {
            return 0;
        }
        try {
            service.applyVerifiedStatus(NotchPayPaymentProvider.CODE, ev.get(),
                    "{\"source\":\"verify\",\"kind\":\"" + kind + "\",\"id\":\"" + providerReference + "\"}");
            return 1;
        } catch (RuntimeException e) {
            log.warn("Notch Pay status check: {} not applied: {}", label, e.toString());
            return 0;
        }
    }
}
