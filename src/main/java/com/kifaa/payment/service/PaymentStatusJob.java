package com.kifaa.payment.service;

import com.kifaa.payment.domain.Payment;
import com.kifaa.payment.provider.PaymentProviderAdapter.Kind;
import com.kifaa.payment.provider.PaymentProviderAdapter.ProviderEvent;
import com.kifaa.payment.provider.PaymentProviderAdapter.RateLimitedException;
import com.kifaa.payment.provider.SasPayPaymentProvider;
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
 * Filet de sécurité des notifications SasPay : si un webhook se perd (panne réseau, site indisponible, webhook mal
 * configuré), les dépôts, paiements et retraits restés en attente sont revérifiés auprès de SasPay
 * (GET /payments/{id}/verify/, GET /payouts/{id}/verify/). Seul un statut final (SUCCESS, FAILED, CANCELLED) est appliqué,
 * par le même chemin qu'une notification signée et avec le même identifiant d'événement : une opération n'est jamais
 * traitée deux fois. Un statut PENDING ne déclenche rien.
 *
 * Fenêtre : opérations créées il y a plus de 2 minutes (laisser le temps au client de valider sur son téléphone et au
 * webhook d'arriver) et moins de 72 heures (au-delà : rapprochement manuel par la finance).
 * Débit : au plus 40 vérifications par passage, toutes les 2 minutes (limite SasPay : 300 requêtes/minute) ;
 * arrêt immédiat du passage sur une réponse 429.
 *
 * Succès tardifs : un paiement classé FAILED ou UNKNOWN au cours des 72 dernières heures est lui aussi revérifié, un
 * passage sur 5 (environ toutes les 10 minutes), au plus 20 par passage : si SasPay le donne finalement réussi, le compte
 * est crédité (voir PaymentService, succès tardif). Un échec déjà connu n'a aucun effet (même identifiant d'événement).
 * Au même rythme, la liste des encaissements réussis chez SasPay est relue (SasPayReconciliationService).
 */
@Component
public class PaymentStatusJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentStatusJob.class);
    static final Duration MIN_AGE = Duration.ofMinutes(2);
    static final Duration MAX_AGE = Duration.ofHours(72);
    static final int BATCH = 40;
    static final int RECHECK_BATCH = 20;
    static final int RECHECK_EVERY = 5;

    private final SasPayPaymentProvider saspay;
    private final PaymentRepository payments;
    private final PayoutRepository payouts;
    private final PaymentService service;
    private final Clock clock;
    private final SasPayReconciliationService reconciliation;
    private int pass;

    public PaymentStatusJob(SasPayPaymentProvider saspay, PaymentRepository payments, PayoutRepository payouts,
                            PaymentService service, Clock clock, SasPayReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
        this.saspay = saspay;
        this.payments = payments;
        this.payouts = payouts;
        this.service = service;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "${kifaa.payments.status-check-initial-ms:60000}",
            fixedDelayString = "${kifaa.payments.status-check-ms:120000}")
    public void run() {
        if (!saspay.enabled()) {
            return;
        }
        Instant now = Instant.now(clock);
        Instant from = now.minus(MAX_AGE);
        Instant to = now.minus(MIN_AGE);
        int budget = BATCH;
        int applied = 0;
        try {
            for (Payment p : payments.pendingAtProvider(SasPayPaymentProvider.CODE, from, to, PageRequest.of(0, budget))) {
                budget--;
                applied += check(Kind.COLLECTION, p.getProviderReference(), "Payment " + p.getReference());
            }
            if (budget > 0 && pass++ % RECHECK_EVERY == 0) {
                // Ce que SasPay a réellement encaissé : crédite tout encaissement réussi d'un paiement KIFAA non confirmé.
                reconciliation.sweep();
                budget -= 5;
                for (Payment p : payments.settledButRecheckable(SasPayPaymentProvider.CODE, from, to,
                        PageRequest.of(0, Math.min(budget, RECHECK_BATCH)))) {
                    budget--;
                    applied += check(Kind.COLLECTION, p.getProviderReference(), "Payment " + p.getReference());
                }
            }
            if (budget > 0) {
                for (Payout p : payouts.sentAwaitingProvider(from, to, PageRequest.of(0, budget))) {
                    applied += check(Kind.PAYOUT, p.getProviderReference(), "Payout " + p.getReference());
                }
            }
        } catch (RateLimitedException e) {
            log.warn("SasPay status check paused: rate limit reached (429), next pass in 2 minutes");
        }
        if (applied > 0) {
            log.info("SasPay status check: {} final status(es) read from verify", applied);
        }
    }

    private int check(Kind kind, String providerReference, String label) {
        Optional<ProviderEvent> ev = saspay.checkStatus(kind, providerReference);
        if (ev.isEmpty()) {
            return 0;
        }
        try {
            service.applyVerifiedStatus(SasPayPaymentProvider.CODE, ev.get(),
                    "{\"source\":\"verify\",\"kind\":\"" + kind + "\",\"id\":\"" + providerReference + "\"}");
            return 1;
        } catch (RuntimeException e) {
            log.warn("SasPay status check: {} not applied: {}", label, e.toString());
            return 0;
        }
    }
}
