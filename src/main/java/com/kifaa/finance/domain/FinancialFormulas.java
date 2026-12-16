package com.kifaa.finance.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Formules financières de KIFAA (instruction technique du 9 déc. 2026), en Java pur : aucun accès base, testables isolément.
 *
 * <p>Variables : SD solde disponible (visible client) ; SP solde réel après commission Notch Pay (administration) ;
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
    /** Déduction de retrait : 1/100 × SD (SD avant l'opération). */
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
     * Dépôt : SD = SD + montant du dépôt ; SP = SP + montant après commission Notch Pay ; CP = 0.
     *
     * @param amount montant du dépôt effectué par le client
     * @param netAfterProvider montant après soustraction des commissions Notch Pay (réellement confirmé par l'agrégateur)
     */
    public static DepositResult deposit(long sd, long sp, long amount, long netAfterProvider) {
        if (amount <= 0 || netAfterProvider < 0 || netAfterProvider > amount) {
            throw new IllegalArgumentException("Invalid deposit amounts: amount=" + amount + " net=" + netAfterProvider);
        }
        return new DepositResult(Math.addExact(sd, amount), Math.addExact(sp, netAfterProvider), amount - netAfterProvider, 0);
    }

    // ------------------------------------------------------------------ retrait

    public enum WithdrawalScenario {
        /** SP - MR &lt; 0 : retrait impossible. */
        A_REFUSED,
        /** SP - MR &gt; 0 : retrait possible avec solde restant. */
        B_PARTIAL,
        /** SP - MR = 0 : retrait total. */
        C_TOTAL
    }

    /**
     * @param sdDebit   montant retiré de SD (SD avant - SD après)
     * @param spFormula SP après la formule (scénario B : SP - MR)
     * @param spAfter   SP conservé après l'opération : SP formule - CP (la commission prélevée n'appartient plus au client ;
     *                  sans cette déduction, la même somme générerait de nouveau une CP au retrait suivant)
     * @param refusalReason null si accepté ; SP_INSUFFICIENT (scénario A) ou SD_WOULD_BE_NEGATIVE
     */
    public record WithdrawalResult(WithdrawalScenario scenario, long mr, long onePercentOfSd, long sdAfter, long sdDebit,
                                   long spFormula, long cp, long spAfter, String refusalReason) {
        public boolean refused() {
            return refusalReason != null;
        }
    }

    /**
     * Retrait. Scénario A (SP - MR &lt; 0) : refus. Scénario C (SP - MR = 0) : SD = 0, SP = 0, CP = 0.
     * Scénario B (SP - MR &gt; 0) : SD = SD - (MR + 1/100 × SD) ; SP = SP - MR ; CP = SP - SD si &gt; 0 sinon 0
     * (SP et SD après mise à jour). Garde-fou : refus si le nouveau SD serait négatif (aucun solde client négatif).
     */
    public static WithdrawalResult withdrawal(long sd, long sp, long mr, RoundingMode mode) {
        if (mr <= 0) {
            throw new IllegalArgumentException("MR must be positive");
        }
        long diff = sp - mr;
        if (diff < 0) {
            return new WithdrawalResult(WithdrawalScenario.A_REFUSED, mr, 0, sd, 0, sp, 0, sp, "SP_INSUFFICIENT");
        }
        if (diff == 0) {
            return new WithdrawalResult(WithdrawalScenario.C_TOTAL, mr, 0, 0, sd, 0, 0, 0, null);
        }
        long onePct = percentOf(sd, WITHDRAWAL_DEDUCTION_PERCENT, mode);
        long sdAfter = sd - (mr + onePct);
        long spFormula = sp - mr;
        if (sdAfter < 0) {
            return new WithdrawalResult(WithdrawalScenario.B_PARTIAL, mr, onePct, sd, 0, sp, 0, sp, "SD_WOULD_BE_NEGATIVE");
        }
        long cp = spFormula - sdAfter > 0 ? spFormula - sdAfter : 0;
        return new WithdrawalResult(WithdrawalScenario.B_PARTIAL, mr, onePct, sdAfter, sd - sdAfter, spFormula, cp, spFormula - cp, null);
    }

    /**
     * Plus grand montant de retrait MP (au moins {@code min}) que {@link #withdrawal} accepte, la commission Notch Pay
     * dépendant de MP (MR = MP - commission). Mêmes formules que la réservation : le montant annoncé est toujours accepté.
     * Renvoie 0 si aucun montant n'est possible.
     */
    public static long maxWithdrawal(long sd, long sp, long min, java.util.function.LongUnaryOperator providerFee, RoundingMode mode) {
        if (sd <= 0 || sp <= 0) {
            return 0;
        }
        long hi = sp + sp / 5 + 10_000; // au-delà, MR dépasse forcément SP
        // Cas général (scénario B : il reste un solde) : MR ≤ SP - 1 et SD - (MR + 1 % de SD) ≥ 0, croissant avec MP.
        long partial = largest(min, hi, mp -> {
            WithdrawalResult r = tryWithdrawal(sd, sp, mp, providerFee, mode);
            return r != null && !r.refused() && r.scenario() == WithdrawalScenario.B_PARTIAL;
        });
        // Retrait total (scénario C) : MR exactement égal à SP.
        long total = largest(min, hi, mp -> {
            WithdrawalResult r = tryWithdrawal(sd, sp, mp, providerFee, mode);
            return r != null && r.mr() <= sp;
        });
        WithdrawalResult t = total == 0 ? null : tryWithdrawal(sd, sp, total, providerFee, mode);
        long best = t != null && !t.refused() ? Math.max(partial, total) : partial;
        WithdrawalResult check = best == 0 ? null : tryWithdrawal(sd, sp, best, providerFee, mode);
        return check != null && !check.refused() ? best : 0;
    }

    /** Plus grand montant de transfert MT que {@link #transfer} accepte (frais p × MT compris) ; 0 si aucun. */
    public static long maxTransfer(long sdf, long spf, BigDecimal p, RoundingMode mode) {
        if (sdf <= 0 || spf <= 1) {
            return 0;
        }
        return largest(1, Math.min(sdf, spf), mt -> !transfer(sdf, spf, 0, 0, mt, p, mode).refused());
    }

    private static WithdrawalResult tryWithdrawal(long sd, long sp, long mp, java.util.function.LongUnaryOperator fee, RoundingMode mode) {
        long f = fee.applyAsLong(mp);
        long mr = mp - f;
        return f < 0 || mr <= 0 ? null : withdrawal(sd, sp, mr, mode);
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
