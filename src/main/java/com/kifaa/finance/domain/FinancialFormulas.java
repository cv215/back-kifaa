package com.kifaa.finance.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Formules financières de KIFAA (instruction technique du 9 déc. 2026), en Java pur : aucun accès base, testables isolément.
 *
 * <p>Variables : SD solde disponible (visible client) ; SP solde réel après commission SasPay (administration) ;
 * CP commission KIFAA ; MP montant de retrait demandé ; MR montant réel retirable ; MT montant de transfert ;
 * p taux de frais de transfert selon le type d'utilisateur.</p>
 *
 * <p>Précision : tous les calculs se font en {@link BigDecimal} ; les montants sont des FCFA entiers (XAF n'a pas de
 * décimales). Le SEUL arrondi est {@link #percentOf}, au FCFA entier, avec le mode choisi dans la version des règles
 * approuvée par le Super Admin. Aucun double / float.</p>
 */
public final class FinancialFormulas {

    public static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    /** CP sur un dépôt. */
    public static final BigDecimal DEPOSIT_COMMISSION_PERCENT = BigDecimal.ZERO;
    /** Ancienne déduction de retrait (1/100 × SD), conservée pour l'historique des versions de règles. */
    public static final BigDecimal WITHDRAWAL_DEDUCTION_PERCENT = BigDecimal.ONE;
    /** CP sur un transfert : 1,5/100 × MT. */
    public static final BigDecimal TRANSFER_COMMISSION_PERCENT = new BigDecimal("1.5");
    /** Valeurs autorisées pour p (en %) : 5/100, 4/100, 3,5/100. */
    public static final List<BigDecimal> ALLOWED_TRANSFER_RATES = List.of(new BigDecimal("5"), new BigDecimal("4"), new BigDecimal("3.5"));

    private FinancialFormulas() {
    }

    public static boolean isAllowedTransferRate(BigDecimal p) {
        return p != null && ALLOWED_TRANSFER_RATES.stream().anyMatch(a -> a.compareTo(p) == 0);
    }

    /** Arrondi centralisé : percent % de base, arrondi au FCFA entier selon {@code mode}. */
    public static long percentOf(long base, BigDecimal percent, RoundingMode mode) {
        return BigDecimal.valueOf(base).multiply(percent).divide(HUNDRED, 0, mode).longValueExact();
    }

    // ------------------------------------------------------------------ dépôt

    public record DepositResult(long sdAfter, long spAfter, long providerFee, long cp) {
    }

    /**
     * Dépôt : SD = SD + montant du dépôt ; SP = SP + montant après commission SasPay ; CP = 0.
     *
     * @param amount montant du dépôt effectué par le client
     * @param netAfterProvider montant après soustraction des commissions SasPay (réellement confirmé par l'agrégateur)
     */
    public static DepositResult deposit(long sd, long sp, long amount, long netAfterProvider) {
        if (amount <= 0 || netAfterProvider < 0 || netAfterProvider > amount) {
            throw new IllegalArgumentException("Invalid deposit amounts: amount=" + amount + " net=" + netAfterProvider);
        }
        return new DepositResult(Math.addExact(sd, amount), Math.addExact(sp, netAfterProvider), amount - netAfterProvider, 0);
    }

    // ------------------------------------------------------------------ retrait

    /** Montant minimal d'un retrait (FCFA). */
    public static final long MIN_WITHDRAWAL = 3_000;
    /** Commission KIFAA sur un retrait : comptes clients et fournisseurs (particuliers). */
    public static final BigDecimal WITHDRAWAL_RATE_INDIVIDUAL = new BigDecimal("2");
    /** Commission KIFAA sur un retrait : comptes entreprise. */
    public static final BigDecimal WITHDRAWAL_RATE_BUSINESS = BigDecimal.ONE;

    /**
     * @param mp         montant saisi par le client, débité de son solde disponible
     * @param commission commission KIFAA = taux × MP
     * @param sentAmount montant envoyé à SasPay = MP - commission (SasPay y prélève sa commission)
     * @param providerFee commission SasPay sur le montant envoyé
     * @param received   montant reçu par le client = MP - commission - commission SasPay (toujours &lt; MP)
     * @param refusalReason null si accepté ; INSUFFICIENT_BALANCE (MP &gt; SD) ou AMOUNT_TOO_LOW (rien à recevoir)
     */
    public record WithdrawalResult(long mp, BigDecimal rate, long commission, long sentAmount, long providerFee, long received,
                                   long sdAfter, String refusalReason) {
        public boolean refused() {
            return refusalReason != null;
        }
    }

    /** Commission KIFAA d'un retrait de MP. */
    public static long withdrawalCommission(long mp, BigDecimal rate, RoundingMode mode) {
        return percentOf(mp, rate, mode);
    }

    /**
     * Retrait : SD = SD - MP ; KIFAA garde taux × MP ; SasPay reçoit MP - commission et y prélève sa propre commission ;
     * le client reçoit MP - commission KIFAA - commission SasPay. Refus si MP &gt; SD (aucun solde négatif) ou si le
     * montant à recevoir serait nul.
     *
     * @param providerFee commission SasPay calculée sur {@code mp - withdrawalCommission(mp, rate, mode)}
     */
    public static WithdrawalResult withdrawal(long sd, long mp, BigDecimal rate, long providerFee, RoundingMode mode) {
        if (mp <= 0 || providerFee < 0) {
            throw new IllegalArgumentException("Invalid withdrawal amounts");
        }
        long commission = withdrawalCommission(mp, rate, mode);
        long sent = mp - commission;
        long received = sent - providerFee;
        String refusal = mp > sd ? "INSUFFICIENT_BALANCE" : received <= 0 ? "AMOUNT_TOO_LOW" : null;
        return new WithdrawalResult(mp, rate, commission, sent, providerFee, received, refusal == null ? sd - mp : sd, refusal);
    }

    /** Plus grand montant de transfert MT que {@link #transfer} accepte (frais p × MT compris) ; 0 si aucun. */
    public static long maxTransfer(long sdf, long spf, BigDecimal p, RoundingMode mode) {
        if (sdf <= 0 || spf <= 1) {
            return 0;
        }
        return largest(1, Math.min(sdf, spf), mt -> !transfer(sdf, spf, 0, 0, mt, p, mode).refused());
    }

    /** Plus grande valeur de [lo, hi] vérifiant {@code ok} (supposé vrai jusqu'à un seuil, puis faux) ; 0 si aucune. */
    private static long largest(long lo, long hi, java.util.function.LongPredicate ok) {
        if (lo > hi || !ok.test(lo)) {
            return 0;
        }
        while (lo < hi) {
            long mid = lo + (hi - lo + 1) / 2;
            if (ok.test(mid)) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    // ------------------------------------------------------------------ transfert

    /**
     * @param unallocatedFee p × MT - CP : part des frais de transfert hors commission KIFAA (affectation à valider)
     * @param refusalReason null si accepté ; SPF_CONDITION (SPf - (MT + p×MT) ≤ 0) ou SDF_INSUFFICIENT
     */
    public record TransferResult(BigDecimal p, long fee, long totalDebited, long cp, long unallocatedFee,
                                 long senderSdAfter, long senderSpAfter, long recipientSdAfter, long recipientSpAfter,
                                 String refusalReason) {
        public boolean refused() {
            return refusalReason != null;
        }
    }

    /**
     * Transfert : débit = MT + p × MT ; SDf = SDf - débit ; SPf = SPf - débit ; SDR = SDR + MT ; SPR = SPR + MT ;
     * CP = 1,5/100 × MT. Condition (confirmée par le Super Admin) : refus si SPf - (MT + p × MT) ≤ 0.
     */
    public static TransferResult transfer(long sdf, long spf, long sdr, long spr, long mt, BigDecimal p, RoundingMode mode) {
        if (mt <= 0) {
            throw new IllegalArgumentException("MT must be positive");
        }
        if (!isAllowedTransferRate(p)) {
            throw new IllegalArgumentException("p must be 5, 4 or 3.5 %");
        }
        long fee = percentOf(mt, p, mode);
        long total = Math.addExact(mt, fee);
        long cp = percentOf(mt, TRANSFER_COMMISSION_PERCENT, mode);
        String refusal = spf - total <= 0 ? "SPF_CONDITION" : sdf - total < 0 ? "SDF_INSUFFICIENT" : null;
        if (refusal != null) {
            return new TransferResult(p, fee, total, cp, fee - cp, sdf, spf, sdr, spr, refusal);
        }
        return new TransferResult(p, fee, total, cp, fee - cp, sdf - total, spf - total, Math.addExact(sdr, mt),
                Math.addExact(spr, mt), null);
    }
}
