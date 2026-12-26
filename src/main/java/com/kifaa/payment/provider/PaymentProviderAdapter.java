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
     * Commission que l'agrégateur prélèvera sur un décaissement de {@code amount} (le bénéficiaire reçoit
     * amount - commission). Vide si le prestataire ne publie pas son tarif : le retrait est alors refusé (aucun taux inventé).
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
                         String destinationAccount, String beneficiaryName) {
    }

    /**
     * @param ussdCode    code à composer si la demande de confirmation n'apparaît pas sur le téléphone (null sinon)
     * @param checkoutUrl page de paiement hébergée par l'opérateur (https), quand le paiement ne se fait pas par une demande
     *                    poussée sur le téléphone : le client DOIT l'ouvrir, sinon aucun paiement n'a lieu. Null sinon.
     */
    record InitResult(String providerReference, String instructions, String checkoutUrl, String ussdCode) {
        public InitResult(String providerReference, String instructions, String checkoutUrl) {
            this(providerReference, instructions, checkoutUrl, null);
        }

        public InitResult(String providerReference, String instructions) {
            this(providerReference, instructions, null);
        }
    }

    /** Nature de l'opération dont on demande le statut au prestataire. */
    enum Kind { COLLECTION, PAYOUT }

    /** Motif d'échec d'une opération, tel que le prestataire le donne (texte lisible), ou vide. */
    default java.util.Optional<String> failureReason(String providerReference) {
        return java.util.Optional.empty();
    }

    /**
     * Statut réel d'une opération, demandé au prestataire (filet de sécurité si une notification se perd).
     * Vide tant que l'opération est en cours, ou si le prestataire n'offre pas cette vérification.
     * L'événement rendu porte le MÊME identifiant que la notification correspondante : traité une seule fois.
     */
    default java.util.Optional<ProviderEvent> checkStatus(Kind kind, String providerReference) {
        return java.util.Optional.empty();
    }

    /** PENDING : notification informative (création, test), à journaliser sans effet financier. */
    enum Outcome { SUCCEEDED, FAILED, UNKNOWN, PENDING }

    /**
     * @param amount     montant demandé (montant de l'opération)
     * @param fee        commission réellement appliquée par le prestataire (null si non communiquée)
     * @param netAmount  montant net après commission (null si non communiqué)
     * @param charged    montant réellement débité au payeur (null si non communiqué)
     * @param feeMode    ADD_ON ou DEDUCTED (null si non communiqué) ; retrait ADD_ON : amount = montant envoyé (MR)
     * @param reason     motif d'échec lisible (null si non communiqué)
     * @param merchantReference référence envoyée par KIFAA : retrouve une opération dont la réponse initiale s'est perdue
     */
    record ProviderEvent(String eventId, String providerReference, Outcome outcome, long amount, Long fee, Long netAmount,
                         Long charged, String feeMode, String reason, String merchantReference) {
        public ProviderEvent(String eventId, String providerReference, Outcome outcome, long amount, Long fee,
                             Long netAmount, Long charged, String feeMode) {
            this(eventId, providerReference, outcome, amount, fee, netAmount, charged, feeMode, null, null);
        }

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
        private final String reason;

        public ProviderException(String message, boolean refused, Throwable cause) {
            this(message, refused, cause, null);
        }

        /** @param reason motif lisible donné par le prestataire (affiché à l'utilisateur), ou null */
        public ProviderException(String message, boolean refused, Throwable cause, String reason) {
            super(message, cause);
            this.refused = refused;
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }

        /** true : refus explicite (4xx) ; false : panne/délai, résultat inconnu côté prestataire. */
        public boolean refused() {
            return refused;
        }
    }

    /** Limite de débit du prestataire atteinte (HTTP 429) : espacer les appels, ne pas boucler. */
    class RateLimitedException extends ProviderException {
        public RateLimitedException(String message, Throwable cause) {
            super(message, false, cause);
        }
    }
}
