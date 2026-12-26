package com.kifaa.finance.service;

import com.kifaa.finance.domain.FinancialFormulas;
import com.kifaa.finance.domain.FinancialFormulas.DepositResult;
import com.kifaa.finance.domain.FinancialFormulas.TransferResult;
import com.kifaa.finance.domain.FinancialFormulas.WithdrawalResult;
import com.kifaa.finance.domain.FinancialRuleVersion;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.ledger.domain.AccountKind;
import com.kifaa.ledger.domain.JournalDraft;
import com.kifaa.ledger.service.LedgerService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.error.BusinessException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moteur financier centralisé : SEUL endroit où SD, SP, CP et SA évoluent pour un dépôt, un retrait ou un transfert.
 *
 * <ul>
 *   <li>SD = compte USER_AVAILABLE du grand livre (visible par le client) ;</li>
 *   <li>SP = SD - frais SasPay non recouvrés (table user_financial_states ; administration autorisée uniquement) ;</li>
 *   <li>CP = commission KIFAA, créditée au compte PLATFORM_COMMISSION ;</li>
 *   <li>SA = solde du compte PLATFORM_COMMISSION (Super Admin uniquement).</li>
 * </ul>
 *
 * Chaque opération s'exécute dans la transaction MySQL de l'appelant (propagation MANDATORY) : écritures du grand livre,
 * état réel et journal financier sont validés ensemble ou annulés ensemble. Les comptes concernés sont verrouillés
 * (état réel puis solde, dans l'ordre des identifiants) avant tout calcul. Le journal financier est append-only et
 * l'unicité (type, référence) empêche une double exécution.
 */
@Service
public class FinancialEngine {

    /** Motif interne d'un refus (lié à SP) : journal serveur uniquement, jamais renvoyé au client. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(FinancialEngine.class);

    public record Balances(long sd, long sp, long uncoveredProviderFees) {
    }

    public record WithdrawalPlan(long mp, long providerFee, WithdrawalResult result, long sdBefore, long spBefore,
                                 FinancialRuleVersion version) {
    }

    public record TransferPlan(String senderType, TransferResult result, long sdBefore, long spBefore,
                               FinancialRuleVersion version) {
    }

    private final LedgerService ledger;
    private final FinancialRuleService rules;
    private final JdbcTemplate jdbc;
    private final AppEnvironment env;
    private final com.kifaa.risk.UnverifiedPricing pricing;

    public FinancialEngine(LedgerService ledger, FinancialRuleService rules, JdbcTemplate jdbc, AppEnvironment env,
                           com.kifaa.risk.UnverifiedPricing pricing) {
        this.ledger = ledger;
        this.rules = rules;
        this.jdbc = jdbc;
        this.env = env;
        this.pricing = pricing;
    }

    /**
     * Taux p de l'expéditeur : celui de la version active selon son profil, ou le tarif « documents non validés »
     * (5 %) tant que ses documents ne sont pas validés.
     */
    BigDecimal transferRate(FinancialRuleVersion v, User sender) {
        BigDecimal normal = FinancialRuleService.transferRate(v, sender);
        return pricing.rateFor(sender.getId()).filter(FinancialFormulas::isAllowedTransferRate).orElse(normal);
    }

    // ================================================================== lecture

    /** SD et SP d'un compte (sans verrou) : SP réservé à l'administration autorisée. */
    @Transactional(readOnly = true)
    public Balances balances(Long userId) {
        long sd = ledger.userBalance(userId, AccountKind.USER_AVAILABLE);
        List<Long> u = jdbc.queryForList("SELECT uncovered_provider_fees FROM user_financial_states WHERE user_id = ?", Long.class, userId);
        long unc = u.isEmpty() ? 0 : u.get(0);
        return new Balances(sd, sd - unc, unc);
    }

    /** SA : solde administratif de KIFAA. */
    @Transactional(readOnly = true)
    public long administrativeBalance() {
        return ledger.balanceOf("PLATFORM_COMMISSION:" + env.financial());
    }

    // ================================================================== vue d'ensemble (Super Admin)

    /**
     * Argent de la plateforme, lu dans le grand livre (jamais estimé) :
     * - fonds des utilisateurs (disponible, bloqué en séquestre, retraits en cours, parrainage) : ce que KIFAA doit ;
     * - fonds chez le prestataire (compte de compensation SasPay) ;
     * - bénéfices : commissions KIFAA (SA), frais de transfert à affecter, frais prestataire pris en charge, résultat net.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> platformOverview(java.time.Instant dayStart, java.time.Instant monthStart) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        long available = ledger.totalOfKind(AccountKind.USER_AVAILABLE);
        long blocked = ledger.totalOfKind(AccountKind.USER_BLOCKED);
        long pendingPayout = ledger.totalOfKind(AccountKind.USER_PENDING_PAYOUT);
        long referral = ledger.totalOfKind(AccountKind.USER_REFERRAL);
        long commission = ledger.totalOfKind(AccountKind.PLATFORM_COMMISSION);
        long transferFees = ledger.totalOfKind(AccountKind.PLATFORM_TRANSFER_FEES);
        long providerFees = ledger.totalOfKind(AccountKind.PLATFORM_PROVIDER_FEES);
        m.put("environment", env.financial());
        m.put("usersAvailable", available);
        m.put("usersBlocked", blocked);
        m.put("usersPendingPayout", pendingPayout);
        m.put("usersReferral", referral);
        m.put("usersTotal", available + blocked + pendingPayout + referral);
        m.put("providerHeld", ledger.totalOfKind(AccountKind.PROVIDER_CLEARING));
        m.put("profitCommission", commission);
        m.put("profitTransferFees", transferFees);
        m.put("providerFeesAbsorbed", providerFees);
        m.put("profitNet", commission + transferFees - providerFees);
        m.put("profitToday", ledger.totalOfKindSince(AccountKind.PLATFORM_COMMISSION, dayStart)
                + ledger.totalOfKindSince(AccountKind.PLATFORM_TRANSFER_FEES, dayStart)
                - ledger.totalOfKindSince(AccountKind.PLATFORM_PROVIDER_FEES, dayStart));
        m.put("profitMonth", ledger.totalOfKindSince(AccountKind.PLATFORM_COMMISSION, monthStart)
                + ledger.totalOfKindSince(AccountKind.PLATFORM_TRANSFER_FEES, monthStart)
                - ledger.totalOfKindSince(AccountKind.PLATFORM_PROVIDER_FEES, monthStart));
        Long unc = jdbc.queryForObject("SELECT COALESCE(SUM(uncovered_provider_fees), 0) FROM user_financial_states", Long.class);
        m.put("uncoveredProviderFees", unc == null ? 0 : unc);
        m.put("depositsToday", flow("payments", "purpose = 'DEPOSIT' AND status = 'CONFIRMED' AND confirmed_at >= ?", dayStart));
        m.put("depositsMonth", flow("payments", "purpose = 'DEPOSIT' AND status = 'CONFIRMED' AND confirmed_at >= ?", monthStart));
        m.put("payoutsMonth", flow("payouts", "status = 'CONFIRMED' AND created_at >= ?", monthStart));
        m.put("adminAdjustments", ledger.totalOfKind(AccountKind.PLATFORM_ADJUSTMENTS));
        m.put("ledgerImbalance", ledger.globalImbalance());
        return m;
    }

    private Map<String, Long> flow(String table, String where, java.time.Instant since) {
        Map<String, Object> r = jdbc.queryForMap("SELECT COUNT(*) AS n, COALESCE(SUM(amount), 0) AS total FROM " + table
                + " WHERE environment = ? AND " + where, env.financial(), java.sql.Timestamp.from(since));
        return Map.of("count", ((Number) r.get("n")).longValue(), "amount", ((Number) r.get("total")).longValue());
    }

    // ================================================================== ajustement manuel (Super Admin)

    public record Adjustment(String reference, String direction, long amount, long sdBefore, long sdAfter, boolean alreadyDone) {
    }

    /**
     * Crédit ou débit manuel du solde disponible (SD) d'un client par le Super Admin. Contrepartie : PLATFORM_ADJUSTMENTS,
     * le grand livre reste équilibré. Un débit ne peut jamais rendre le solde négatif. Rejouer la même référence ne
     * produit aucun second mouvement.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Adjustment adminAdjust(Long userId, String reference, boolean credit, long amount, String reason, Long actorId) {
        if (amount <= 0) {
            throw BusinessException.unprocessable("INVALID_AMOUNT", "Amount must be positive");
        }
        String type = credit ? "ADMIN_CREDIT" : "ADMIN_DEBIT";
        long unc = lockState(userId);
        long sd = ledger.lockedUserBalance(userId, AccountKind.USER_AVAILABLE);
        String key = "admin-adjust:" + reference;
        if (ledger.isPosted(key)) {
            return new Adjustment(reference, type, amount, sd, sd, true);
        }
        String user = ledger.userAccount(userId, AccountKind.USER_AVAILABLE);
        String adj = ledger.platformAdjustmentsAccount();
        JournalDraft d = new JournalDraft(type, key, (credit ? "Crédit KIFAA " : "Débit KIFAA ") + reference + " : " + reason);
        if (credit) {
            d.debit(adj, amount).credit(user, amount);
        } else {
            if (amount > sd) {
                throw BusinessException.unprocessable("ADJUST_INSUFFICIENT_BALANCE", "Balance too low for this debit");
            }
            d.debit(user, amount).credit(adj, amount);
        }
        LedgerService.PostResult r = ledger.post(d, null, reference, actorId);
        if (r.alreadyPosted()) {
            return new Adjustment(reference, type, amount, sd, sd, true);
        }
        long sdAfter = credit ? sd + amount : sd - amount;
        long uncAfter = Math.min(unc, sdAfter);
        setUncovered(userId, uncAfter);
        Map<String, Object> op = base(type, reference, null, userId, amount, null);
        op.put(credit ? "credited_amount" : "debited_amount", amount);
        op.put("sd_before", sd);
        op.put("sd_after", sdAfter);
        op.put("sp_before", sd - unc);
        op.put("sp_after", sdAfter - uncAfter);
        op.put("status", "COMPLETED");
        record(op);
        return new Adjustment(reference, type, amount, sd, sdAfter, false);
    }

    // ================================================================== dépôt

    /**
     * Dépôt confirmé par l'agrégateur : SD += montant du dépôt ; SP += montant après commission SasPay ; CP = 0 ; SA inchangé.
     *
     * @param amount        montant du dépôt (crédité sur SD)
     * @param providerTotal montant encaissé par le prestataire pour ce paiement (montant + éventuels anciens frais client)
     * @param netReceived   montant réellement reçu par KIFAA après commission SasPay (notification)
     * @param legacyClientFee frais facturés au client par l'ancien système (0 pour tout dépôt créé avec le moteur)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void deposit(Long userId, String reference, String providerReference, String providerCode, long amount,
                        long providerTotal, long netReceived, long legacyClientFee) {
        long providerFee = providerTotal - netReceived;
        if (providerFee < 0 || netReceived < 0) {
            throw new IllegalStateException("Incoherent provider amounts");
        }
        long unc = lockState(userId);
        long sd = ledger.lockedUserBalance(userId, AccountKind.USER_AVAILABLE);
        long sp = sd - unc;
        // L'ancien frais client (s'il existe) n'appartient pas au solde réel du client.
        long netForSp = Math.max(0, netReceived - legacyClientFee);
        DepositResult r = FinancialFormulas.deposit(sd, sp, amount, Math.min(amount, netForSp));
        String clearing = ledger.providerClearingAccount(providerCode);
        ledger.post(new JournalDraft("DEPOSIT", "payment:" + reference, "Deposit " + reference)
                .debit(clearing, netReceived)
                .debit(ledger.platformProviderFeesAccount(), providerFee)
                .credit(ledger.userAccount(userId, AccountKind.USER_AVAILABLE), amount)
                .credit(ledger.platformCommissionAccount(), legacyClientFee), null, reference, null);
        setUncovered(userId, r.sdAfter() - r.spAfter());
        Map<String, Object> op = base("DEPOSIT", reference, providerReference, userId, amount, null);
        op.put("provider_fee", providerFee);
        op.put("credited_amount", amount);
        op.put("kifaa_commission", 0);
        op.put("sd_before", sd);
        op.put("sd_after", r.sdAfter());
        op.put("sp_before", sp);
        op.put("sp_after", r.spAfter());
        op.put("status", "COMPLETED");
        record(op);
    }

    /** Commission SasPay prélevée sur le paiement d'une transaction sécurisée : charge de KIFAA, soldes clients inchangés. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void transactionPaymentFee(Long userId, String reference, String providerReference, String providerCode, long amount,
                                      long providerFee) {
        if (providerFee <= 0) {
            return;
        }
        ledger.post(new JournalDraft("PROVIDER_FEE", "provider-fee:" + reference, "SasPay fee on " + reference)
                .debit(ledger.platformProviderFeesAccount(), providerFee)
                .credit(ledger.providerClearingAccount(providerCode), providerFee), null, reference, null);
        Balances b = balances(userId);
        Map<String, Object> op = base("TRANSACTION_PAYMENT_FEE", reference, providerReference, userId, amount, null);
        op.put("provider_fee", providerFee);
        op.put("sd_before", b.sd());
        op.put("sd_after", b.sd());
        op.put("sp_before", b.sp());
        op.put("sp_after", b.sp());
        op.put("status", "COMPLETED");
        record(op);
    }

    // ================================================================== retrait

    /** Simulation sans verrou (aperçu à l'écran) : aucun solde modifié. */
    @Transactional(readOnly = true)
    public WithdrawalPlan previewWithdrawal(Long userId, long mp, long providerFee) {
        FinancialRuleVersion v = rules.requireActive();
        Balances b = balances(userId);
        return new WithdrawalPlan(mp, providerFee, FinancialFormulas.withdrawal(b.sd(), b.sp(), mr(mp, providerFee), v.rounding()),
                b.sd(), b.sp(), v);
    }

    /** Plus grand retrait possible maintenant (mêmes formules que la réservation), sans verrou ; 0 si aucun. */
    @Transactional(readOnly = true)
    public long maxWithdrawal(Long userId, long min, java.util.function.LongUnaryOperator providerFee) {
        FinancialRuleVersion v = rules.requireActive();
        Balances b = balances(userId);
        return FinancialFormulas.maxWithdrawal(b.sd(), b.sp(), min, providerFee, v.rounding());
    }

    /**
     * Réserve un retrait (une seule opération cohérente) : vérifie les soldes sous verrou, refuse sans rien modifier
     * (scénario A ou SD négatif), sinon applique le scénario B ou C, crédite CP au solde administratif et met de côté MP
     * pour le décaissement.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public WithdrawalPlan reserveWithdrawal(Long userId, String reference, long mp, long providerFee) {
        FinancialRuleVersion v = rules.requireActive();
        long unc = lockState(userId);
        long sd = ledger.lockedUserBalance(userId, AccountKind.USER_AVAILABLE);
        long sp = sd - unc;
        WithdrawalResult r = FinancialFormulas.withdrawal(sd, sp, mr(mp, providerFee), v.rounding());
        if (r.refused()) {
            log.info("Withdrawal refused user={} ref={} reason={}", userId, reference, r.refusalReason());
            throw BusinessException.unprocessable("WITHDRAWAL_IMPOSSIBLE",
                    "Your available balance does not allow this withdrawal. Enter a lower amount.");
        }
        // SD baisse de sdDebit ; MP part chez SasPay ; CP au solde administratif ; le reste (1/100 × SD - CP - commission
        // SasPay du retrait) régularise les frais SasPay pris en charge par KIFAA.
        long toFees = r.sdDebit() - mp - r.cp();
        JournalDraft j = new JournalDraft("PAYOUT_RESERVATION", "payout-reserve:" + reference, "Payout " + reference)
                .debit(ledger.userAccount(userId, AccountKind.USER_AVAILABLE), r.sdDebit())
                .credit(ledger.userAccount(userId, AccountKind.USER_PENDING_PAYOUT), mp)
                .credit(ledger.platformCommissionAccount(), r.cp());
        if (toFees >= 0) {
            j.credit(ledger.platformProviderFeesAccount(), toFees);
        } else {
            j.debit(ledger.platformProviderFeesAccount(), -toFees);
        }
        ledger.post(j, null, reference, userId);
        setUncovered(userId, r.sdAfter() - r.spAfter());
        Map<String, Object> op = base("WITHDRAWAL", reference, null, userId, mp, v.getId());
        op.put("scenario", r.scenario().name());
        op.put("provider_fee", providerFee);
        op.put("real_amount", r.mr());
        op.put("deduction_one_pct", r.onePercentOfSd());
        op.put("debited_amount", r.sdDebit());
        op.put("credited_amount", r.mr());
        op.put("kifaa_commission", r.cp());
        op.put("sd_before", sd);
        op.put("sd_after", r.sdAfter());
        op.put("sp_before", sp);
        op.put("sp_formula", r.spFormula());
        op.put("sp_after", r.spAfter());
        op.put("sa_after", administrativeBalance());
        op.put("status", "RESERVED");
        record(op);
        return new WithdrawalPlan(mp, providerFee, r, sd, sp, v);
    }

    /** Décaissement confirmé par SasPay : MP quitte le compte prestataire ; écart de commission signalé, jamais corrigé en silence. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean settleWithdrawal(Long userId, String reference, String providerReference, String providerCode, long mp,
                                    long estimatedFee, Long actualFee) {
        ledger.post(new JournalDraft("PAYOUT_SETTLEMENT", "payout-settle:" + reference, "Payout " + reference)
                .debit(ledger.userAccount(userId, AccountKind.USER_PENDING_PAYOUT), mp)
                .credit(ledger.providerClearingAccount(providerCode), mp), null, reference, null);
        boolean mismatch = actualFee != null && actualFee != estimatedFee;
        Balances b = balances(userId);
        Map<String, Object> op = base("WITHDRAWAL_SETTLED", reference, providerReference, userId, mp, null);
        op.put("provider_fee", actualFee);
        op.put("real_amount", actualFee == null ? null : mp - actualFee);
        op.put("sd_before", b.sd());
        op.put("sd_after", b.sd());
        op.put("sp_before", b.sp());
        op.put("sp_after", b.sp());
        op.put("status", mismatch ? "SETTLED_FEE_MISMATCH" : "SETTLED");
        record(op);
        return mismatch;
    }

    /** Décaissement échoué : écriture inverse de la réservation (SD, CP, SA) et état réel rétabli. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reverseWithdrawal(Long userId, String reference) {
        Map<String, Object> reserved = jdbc.queryForMap("SELECT * FROM financial_operations WHERE operation_type = 'WITHDRAWAL' "
                + "AND reference = ?", reference);
        long unc = lockState(userId);
        long sdBefore = ledger.lockedUserBalance(userId, AccountKind.USER_AVAILABLE);
        ledger.reverse(ledger.postedJournalId("payout-reserve:" + reference), "payout failed", null);
        long sdAfter = ledger.userBalance(userId, AccountKind.USER_AVAILABLE);
        // Écart réel retiré par la réservation : (SD - SP) avant - (SD - SP) après.
        long uncoveredDelta = (num(reserved, "sd_before") - num(reserved, "sp_before")) - (num(reserved, "sd_after") - num(reserved, "sp_after"));
        setUncovered(userId, unc + uncoveredDelta);
        Map<String, Object> op = base("WITHDRAWAL_REVERSED", reference, null, userId, num(reserved, "initial_amount"), null);
        op.put("credited_amount", sdAfter - sdBefore);
        op.put("kifaa_commission", -num(reserved, "kifaa_commission"));
        op.put("sd_before", sdBefore);
        op.put("sd_after", sdAfter);
        op.put("sp_before", sdBefore - unc);
        op.put("sp_after", sdAfter - unc - uncoveredDelta);
        op.put("sa_after", administrativeBalance());
        op.put("status", "REVERSED");
        record(op);
    }

    /**
     * Retrait réservé AVANT l'activation du moteur (anciennes écritures, clé « payout-reserve:{id} ») encore en attente
     * chez le prestataire : il est clôturé avec les écritures de l'époque, sans aucun recalcul (pas de rétroactivité).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void settleLegacyWithdrawal(Long payoutId, String reference, Long userId, String providerCode, long amount) {
        ledger.post(new JournalDraft("PAYOUT_SETTLEMENT", "payout-settle:" + payoutId, "Payout " + reference)
                .debit(ledger.userAccount(userId, AccountKind.USER_PENDING_PAYOUT), amount)
                .credit(ledger.providerClearingAccount(providerCode), amount), null, reference, null);
    }

    /** Échec d'un retrait réservé avant le moteur : l'écriture d'origine est annulée telle quelle. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reverseLegacyWithdrawal(Long payoutId) {
        ledger.reverse(ledger.postedJournalId("payout-reserve:" + payoutId), "payout failed", null);
    }

    // ================================================================== transfert

    @Transactional(readOnly = true)
    public TransferPlan previewTransfer(User sender, Long recipientId, long mt) {
        FinancialRuleVersion v = rules.requireActive();
        BigDecimal p = transferRate(v, sender);
        Balances s = balances(sender.getId());
        Balances r = balances(recipientId);
        return new TransferPlan(FinancialRuleService.senderType(sender),
                FinancialFormulas.transfer(s.sd(), s.sp(), r.sd(), r.sp(), mt, p, v.rounding()), s.sd(), s.sp(), v);
    }

    /** Plus grand transfert possible maintenant pour cet expéditeur (frais compris), sans verrou ; 0 si aucun. */
    @Transactional(readOnly = true)
    public long maxTransfer(User sender) {
        FinancialRuleVersion v = rules.requireActive();
        Balances s = balances(sender.getId());
        return FinancialFormulas.maxTransfer(s.sd(), s.sp(), transferRate(v, sender), v.rounding());
    }

    /**
     * Transfert : vérifie sous verrou la condition confirmée par le Super Admin (refus si SPf - (MT + p×MT) ≤ 0), puis
     * débite l'expéditeur de MT + p×MT, crédite le destinataire de MT, crédite CP = 1,5 % × MT au solde administratif.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public TransferPlan transfer(User sender, Long recipientId, String reference, long mt) {
        FinancialRuleVersion v = rules.requireActive();
        BigDecimal p = transferRate(v, sender);
        Long senderId = sender.getId();
        // Verrous dans l'ordre des identifiants : pas d'interblocage entre deux transferts croisés.
        long uncS;
        long uncR;
        if (senderId < recipientId) {
            uncS = lockState(senderId);
            uncR = lockState(recipientId);
        } else {
            uncR = lockState(recipientId);
            uncS = lockState(senderId);
        }
        long sdS = ledger.lockedUserBalance(senderId, AccountKind.USER_AVAILABLE);
        long sdR = ledger.lockedUserBalance(recipientId, AccountKind.USER_AVAILABLE);
        long spS = sdS - uncS;
        long spR = sdR - uncR;
        TransferResult r = FinancialFormulas.transfer(sdS, spS, sdR, spR, mt, p, v.rounding());
        if (r.refused()) {
            log.info("Transfer refused sender={} ref={} reason={}", senderId, reference, r.refusalReason());
            throw BusinessException.unprocessable("TRANSFER_INSUFFICIENT_BALANCE",
                    "Your balance does not cover the transfer amount and its fees");
        }
        ledger.post(new JournalDraft("TRANSFER", "transfer:" + reference, "Transfer " + reference)
                .debit(ledger.userAccount(senderId, AccountKind.USER_AVAILABLE), r.totalDebited())
                .credit(ledger.userAccount(recipientId, AccountKind.USER_AVAILABLE), mt)
                .credit(ledger.platformCommissionAccount(), r.cp())
                .credit(ledger.platformTransferFeesAccount(), r.unallocatedFee()), null, reference, senderId);
        setUncovered(senderId, r.senderSdAfter() - r.senderSpAfter());
        setUncovered(recipientId, r.recipientSdAfter() - r.recipientSpAfter());
        Map<String, Object> op = base("TRANSFER", reference, null, senderId, mt, v.getId());
        op.put("counterparty_id", recipientId);
        op.put("transfer_rate", p);
        op.put("transfer_fee", r.fee());
        op.put("debited_amount", r.totalDebited());
        op.put("credited_amount", mt);
        op.put("kifaa_commission", r.cp());
        op.put("unallocated_fee", r.unallocatedFee());
        op.put("sd_before", sdS);
        op.put("sd_after", r.senderSdAfter());
        op.put("sp_before", spS);
        op.put("sp_after", r.senderSpAfter());
        op.put("recipient_sd_before", sdR);
        op.put("recipient_sd_after", r.recipientSdAfter());
        op.put("recipient_sp_before", spR);
        op.put("recipient_sp_after", r.recipientSpAfter());
        op.put("sa_after", administrativeBalance());
        op.put("status", "COMPLETED");
        record(op);
        return new TransferPlan(FinancialRuleService.senderType(sender), r, sdS, spS, v);
    }

    // ================================================================== journal

    @Transactional(readOnly = true)
    public List<Map<String, Object>> operations(Long userId, int limit) {
        String sql = "SELECT * FROM financial_operations" + (userId == null ? "" : " WHERE user_id = ? OR counterparty_id = ?")
                + " ORDER BY id DESC LIMIT " + Math.max(1, Math.min(limit, 500));
        List<Map<String, Object>> rows = userId == null ? jdbc.queryForList(sql) : jdbc.queryForList(sql, userId, userId);
        rows.forEach(m -> m.computeIfPresent("created_at", (k, val) -> val instanceof LocalDateTime l ? l.toInstant(ZoneOffset.UTC) : val));
        return rows;
    }

    // ================================================================== outils

    /** MR = MP - commission SasPay (le bénéficiaire reçoit MP moins la commission). */
    static long mr(long mp, long providerFee) {
        long mr = mp - providerFee;
        if (providerFee < 0 || mr <= 0) {
            throw BusinessException.unprocessable("WITHDRAWAL_AMOUNT_TOO_LOW", "Amount does not cover the provider fee");
        }
        return mr;
    }

    /** Crée au besoin puis verrouille l'état réel du compte ; renvoie les frais SasPay non recouvrés. */
    private long lockState(Long userId) {
        jdbc.update("INSERT IGNORE INTO user_financial_states (user_id, uncovered_provider_fees, updated_at) VALUES (?, 0, UTC_TIMESTAMP(6))", userId);
        Long v = jdbc.queryForObject("SELECT uncovered_provider_fees FROM user_financial_states WHERE user_id = ? FOR UPDATE", Long.class, userId);
        return v == null ? 0 : v;
    }

    private void setUncovered(Long userId, long value) {
        jdbc.update("UPDATE user_financial_states SET uncovered_provider_fees = ?, updated_at = UTC_TIMESTAMP(6) WHERE user_id = ?",
                Math.max(0, value), userId);
    }

    private Map<String, Object> base(String type, String reference, String providerReference, Long userId, long amount, Long versionId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("operation_type", type);
        m.put("rule_version_id", versionId);
        m.put("reference", reference);
        m.put("provider_reference", providerReference);
        m.put("user_id", userId);
        m.put("initial_amount", amount);
        m.put("environment", env.financial());
        return m;
    }

    /** Journal append-only : (type, référence) unique, donc une même étape ne peut être enregistrée deux fois. */
    private void record(Map<String, Object> op) {
        StringJoiner cols = new StringJoiner(", ");
        StringJoiner marks = new StringJoiner(", ");
        op.keySet().forEach(k -> { cols.add(k); marks.add("?"); });
        jdbc.update("INSERT INTO financial_operations (" + cols + ", created_at) VALUES (" + marks + ", UTC_TIMESTAMP(6))",
                op.values().toArray());
    }

    private static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }
}
