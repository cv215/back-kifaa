package com.kifaa.payment.provider;

import java.util.Map;
import java.util.Set;

/**
 * Contrat d'intégration d'un prestataire de paiement agréé (MTN MoMo, Orange Money, banque, cartes).
 * Les API réelles ne sont PAS inventées : chaque prestataire retenu (D16) fait l'objet d'un adaptateur
 * écrit à partir de sa documentation officielle et testé dans son environnement de test.
 * Un agrégateur (ex. SasPay) peut couvrir plusieurs moyens de paiement.
 */
public interface PaymentProviderAdapter {

    String code();

    /** Moyens de paiement couverts : MTN_MOMO, ORANGE_MONEY, BANK_TRANSFER, CARD, SANDBOX. */
    Set<String> methods();

    /** L'adaptateur est-il utilisable dans l'instance courante (configuration, environnement) ? */
    boolean enabled();

    /** Initie une collecte. Ne confirme JAMAIS un paiement : seule la notification vérifiée le fait. */
    InitResult initiateCollection(CollectionRequest request);

    /** Initie un décaissement vers une coordonnée vérifiée. */
    InitResult initiatePayout(PayoutRequest request);

    /**
     * Commission que l'agrégateur prélèvera sur un décaissement de {@code amount} (mode DEDUCTED : le bénéficiaire reçoit
     * amount - commission). Vide si le prestataire ne publie pas sa grille : le retrait est alors refusé (aucun taux inventé).
     */
    default java.util.OptionalLong estimatePayoutFee(String method, long amount) {
        return java.util.OptionalLong.empty();
    }

    /** Vérifie la signature de la notification et l'interprète. Lève une exception si la signature est invalide. */
    ProviderEvent verifyAndParse(Map<String, String> headers, String rawBody);

    /** Payeur : coordonnées exigées par certains prestataires (SasPay : nom, prénom, email, téléphone). */
    record Payer(String phone, String email, String firstName, String lastName) {
    }

    /**
     * @param idempotencyKey stable pour une même demande client (rejouer la requête ne doit pas créer
     *                       une seconde opération chez le prestataire)
     */
    record CollectionRequest(String method, String kifaaReference, String idempotencyKey, long amount, Payer payer) {
    }

    record PayoutRequest(String method, String kifaaReference, String idempotencyKey, long amount,
                         String destinationAccount) {
    }

    record InitResult(String providerReference, String instructions) {
    }

    /** PENDING : notification informative (création, test), à journaliser sans effet financier. */
    enum Outcome { SUCCEEDED, FAILED, UNKNOWN, PENDING }

    /**
     * @param amount     montant demandé (montant de l'opération)
     * @param fee        commission réellement appliquée par le prestataire (null si non communiquée)
     * @param netAmount  montant net après commission (null si non communiqué)
     * @param charged    montant réellement débité au payeur (null si non communiqué)
     * @param feeMode    ADD_ON ou DEDUCTED (null si non communiqué)
     */
    record ProviderEvent(String eventId, String providerReference, Outcome outcome, long amount, Long fee, Long netAmount,
                         Long charged, String feeMode) {
        public ProviderEvent(String eventId, String providerReference, Outcome outcome, long amount) {
            this(eventId, providerReference, outcome, amount, null, null, null, null);
        }
    }

    class InvalidSignatureException extends RuntimeException {
        public InvalidSignatureException(String message) {
            super(message);
        }
    }

    /** Le prestataire a refusé la demande ou est injoignable : l'opération n'a pas été créée de notre côté. */
    class ProviderException extends RuntimeException {
        private final boolean refused;

        public ProviderException(String message, boolean refused, Throwable cause) {
            super(message, cause);
            this.refused = refused;
        }

        /** true : refus explicite (4xx) ; false : panne/délai, résultat inconnu côté prestataire. */
        public boolean refused() {
            return refused;
        }
    }
}
