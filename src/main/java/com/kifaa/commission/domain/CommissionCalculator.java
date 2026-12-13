package com.kifaa.commission.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Calcul pur (sans framework) d'une commission selon une règle versionnée.
 *
 * Règles imposées par le CDC :
 *  - le taux et le partage proviennent de la règle, jamais d'une valeur codée en dur ;
 *  - si le partage n'est pas défini, le calcul est refusé (D3) ;
 *  - si le résultat n'est pas un nombre entier de FCFA et qu'aucune règle d'arrondi
 *    n'a été validée, le calcul est refusé (D4).
 */
public final class CommissionCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private CommissionCalculator() {
    }

    public static CommissionResult calculate(long baseAmount, RuleSnapshot rule) {
        if (baseAmount <= 0) {
            throw new CommissionException("INVALID_AMOUNT", "Amount must be strictly positive");
        }
        if (rule == null || !rule.active()) {
            throw new CommissionException("COMMISSION_RULE_NOT_VALIDATED", "No validated commission rule for this category");
        }
        if (rule.payerSharePct() == null || rule.payeeSharePct() == null) {
            throw new CommissionException("COMMISSION_SPLIT_NOT_DEFINED", "Commission split is not defined for this rule");
        }
        if (rule.payerSharePct().add(rule.payeeSharePct()).compareTo(HUNDRED) != 0) {
            throw new CommissionException("COMMISSION_SPLIT_INVALID", "Commission shares must total 100%");
        }

        BigDecimal base = BigDecimal.valueOf(baseAmount);
        BigDecimal total = base.multiply(rule.ratePercent()).divide(HUNDRED);
        BigDecimal payer = total.multiply(rule.payerSharePct()).divide(HUNDRED);

        long totalFcfa = toFcfa(total, rule.roundingMode());
        long payerFcfa = toFcfa(payer, rule.roundingMode());
        long payeeFcfa = totalFcfa - payerFcfa;
        if (payeeFcfa < 0 || payeeFcfa > baseAmount) {
            throw new CommissionException("COMMISSION_INCONSISTENT", "Inconsistent commission split");
        }

        return new CommissionResult(baseAmount, totalFcfa, payerFcfa, payeeFcfa,
                baseAmount + payerFcfa, baseAmount - payeeFcfa);
    }

    /**
     * Part minimale imposée à une partie dont les documents ne sont pas validés : sa part devient au moins
     * {@code rate} % du montant (arrondi selon la règle, à défaut vers le bas). Un taux null laisse la part inchangée.
     */
    public static CommissionResult withMinimumRates(CommissionResult r, BigDecimal payerRate, BigDecimal payeeRate,
                                                    RoundingMode mode) {
        RoundingMode m = mode == null ? RoundingMode.DOWN : mode;
        long payer = payerRate == null ? r.payerPart() : Math.max(r.payerPart(), percent(r.baseAmount(), payerRate, m));
        long payee = payeeRate == null ? r.payeePart() : Math.max(r.payeePart(), percent(r.baseAmount(), payeeRate, m));
        if (payee > r.baseAmount()) {
            throw new CommissionException("COMMISSION_INCONSISTENT", "Inconsistent commission split");
        }
        return new CommissionResult(r.baseAmount(), payer + payee, payer, payee, r.baseAmount() + payer, r.baseAmount() - payee);
    }

    private static long percent(long base, BigDecimal rate, RoundingMode mode) {
        return BigDecimal.valueOf(base).multiply(rate).divide(HUNDRED, 0, mode).longValueExact();
    }

    private static long toFcfa(BigDecimal value, RoundingMode mode) {
        BigDecimal stripped = value.stripTrailingZeros();
        if (stripped.scale() <= 0) {
            return stripped.longValueExact();
        }
        if (mode == null) {
            throw new CommissionException("ROUNDING_RULE_NOT_DEFINED",
                    "Result is not a whole FCFA amount and no rounding rule has been validated");
        }
        return value.setScale(0, mode).longValueExact();
    }

    /** Vue immuable d'une règle au moment du calcul. */
    public record RuleSnapshot(boolean active, BigDecimal ratePercent, BigDecimal payerSharePct,
                               BigDecimal payeeSharePct, RoundingMode roundingMode) {
    }

    /**
     * @param payerTotal montant total à payer par le payeur (client / expéditeur)
     * @param payeeNet   montant net reçu par le bénéficiaire (fournisseur / destinataire)
     */
    public record CommissionResult(long baseAmount, long total, long payerPart, long payeePart,
                                   long payerTotal, long payeeNet) {
    }

    public static final class CommissionException extends RuntimeException {
        private final String code;

        public CommissionException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
