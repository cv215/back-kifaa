package com.kifaa.transaction.service;

import com.kifaa.commission.service.CommissionService;
import com.kifaa.commission.service.CommissionService.Quote;
import com.kifaa.delivery.DeliveryEvent;
import com.kifaa.delivery.DeliveryEventRepository;
import com.kifaa.delivery.DeliveryProof;
import com.kifaa.delivery.DeliveryProofRepository;
import com.kifaa.delivery.HandoverOtp;
import com.kifaa.delivery.HandoverOtpRepository;
import com.kifaa.dispute.Dispute;
import com.kifaa.dispute.DisputeRepository;
import com.kifaa.document.FileValidator;
import com.kifaa.document.StorageService;
import com.kifaa.escrow.FundsControlService;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.kyc.service.KycService.FileContent;
import com.kifaa.notification.UserNotifier;
import com.kifaa.risk.FinanceGuard;
import com.kifaa.risk.UnverifiedPricing;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.domain.TransactionStatus;
import com.kifaa.transaction.domain.TransactionStatusHistory;
import com.kifaa.transaction.domain.TransactionTermsVersion;
import com.kifaa.transaction.domain.TransactionTermsVersion.DeliveryMode;
import com.kifaa.transaction.repository.TransactionRepository;
import com.kifaa.transaction.repository.TransactionStatusHistoryRepository;
import com.kifaa.transaction.repository.TransactionTermsVersionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Cycle complet de l'achat sécurisé / vente de service (CDC §9). */
@Service
public class TransactionService {

    public enum PartyRole { CLIENT, SUPPLIER }

    public record TermsInput(long amount, String description, DeliveryMode deliveryMode, int shippingDelayDays) {
    }

    private static final DateTimeFormatter REF_DATE = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private static final int HANDOVER_OTP_HOURS = 72;
    private static final int HANDOVER_OTP_MAX_ATTEMPTS = 5;
    /** Au plus 20 photos de preuve par transaction (évite le remplissage abusif du stockage). */
    public static final int MAX_PROOFS = 20;
    /** Une relance « confirmez la réception » au plus toutes les 12 heures. */
    private static final long RECEIPT_REQUEST_COOLDOWN_SECONDS = 12 * 3600L;

    private final TransactionRepository transactions;
    private final TransactionTermsVersionRepository terms;
    private final TransactionStatusHistoryRepository history;
    private final DeliveryEventRepository deliveryEvents;
    private final HandoverOtpRepository handoverOtps;
    private final DeliveryProofRepository proofs;
    private final StorageService storage;
    private final DisputeRepository disputes;
    private final UserRepository users;
    private final CommissionService commissions;
    private final FundsControlService funds;
    private final FinanceGuard guard;
    private final UserNotifier notifier;
    private final AuditService audit;
    private final AppEnvironment env;
    private final KifaaProperties props;
    private final Clock clock;
    private final UnverifiedPricing pricing;

    public TransactionService(TransactionRepository transactions, TransactionTermsVersionRepository terms,
                              TransactionStatusHistoryRepository history, DeliveryEventRepository deliveryEvents,
                              HandoverOtpRepository handoverOtps, DeliveryProofRepository proofs, StorageService storage,
                              DisputeRepository disputes, UserRepository users,
                              CommissionService commissions, FundsControlService funds, FinanceGuard guard,
                              UserNotifier notifier, AuditService audit, AppEnvironment env, KifaaProperties props,
                              Clock clock, UnverifiedPricing pricing) {
        this.transactions = transactions;
        this.terms = terms;
        this.history = history;
        this.deliveryEvents = deliveryEvents;
        this.handoverOtps = handoverOtps;
        this.proofs = proofs;
        this.storage = storage;
        this.disputes = disputes;
        this.users = users;
        this.commissions = commissions;
        this.funds = funds;
        this.guard = guard;
        this.notifier = notifier;
        this.audit = audit;
        this.env = env;
        this.props = props;
        this.clock = clock;
        this.pricing = pricing;
    }

    /** Frais d'une transaction pour ces deux parties, avec le tarif « documents non validés » de chacune. */
    private Quote quoteFor(String category, long amount, Long clientId, Long supplierId) {
        return commissions.quote(category, amount, pricing.rateFor(clientId).orElse(null),
                pricing.rateFor(supplierId).orElse(null));
    }

    public record FeePreview(Quote quote, boolean clientUnverified, boolean supplierUnverified) {
    }

    /** Aperçu exact des frais avant la création (mêmes calculs que {@link #create}). */
    @Transactional(readOnly = true)
    public FeePreview previewFees(Long actorId, PartyRole role, String counterpartyCode, Transaction.Type type, long amount) {
        if (amount <= 0) {
            throw BusinessException.badRequest("INVALID_AMOUNT", "Amount must be positive");
        }
        User counterparty = counterparty(actorId, counterpartyCode);
        Long clientId = role == PartyRole.CLIENT ? actorId : counterparty.getId();
        Long supplierId = role == PartyRole.SUPPLIER ? actorId : counterparty.getId();
        return new FeePreview(quoteFor(categoryFor(type, role), amount, clientId, supplierId),
                pricing.rateFor(clientId).isPresent(), pricing.rateFor(supplierId).isPresent());
    }

    private User counterparty(Long actorId, String counterpartyCode) {
        User counterparty = users.findByUserCode(counterpartyCode.trim().toUpperCase())
                .filter(u -> u.getStatus() == User.Status.ACTIVE && u.getAccountType() != User.AccountType.STAFF)
                .orElseThrow(() -> BusinessException.notFound("COUNTERPARTY_NOT_FOUND", "No active user with this ID"));
        if (counterparty.getId().equals(actorId)) {
            throw BusinessException.badRequest("COUNTERPARTY_IS_SELF", "You cannot transact with yourself");
        }
        return counterparty;
    }

    // ---------- Création et négociation ----------

    @Transactional
    public Transaction create(Long actorId, PartyRole role, String counterpartyCode, Transaction.Type type, TermsInput input) {
        validateTerms(input);
        guard.requireEligible(actorId, role == PartyRole.SUPPLIER);
        User counterparty = counterparty(actorId, counterpartyCode);
        Long clientId = role == PartyRole.CLIENT ? actorId : counterparty.getId();
        Long supplierId = role == PartyRole.SUPPLIER ? actorId : counterparty.getId();
        String category = categoryFor(type, role);
        Quote quote = quoteFor(category, input.amount(), clientId, supplierId);

        Instant now = Instant.now(clock);
        Transaction tx = transactions.save(new Transaction(newReference(now), type, clientId, supplierId, actorId,
                env.financial(), now));
        TransactionTermsVersion v = terms.save(buildTerms(tx.getId(), 1, input, actorId, quote, now));
        acceptFor(tx, v, actorId, now);
        commissions.record(quote, "TRANSACTION", tx.getReference() + "#v1");
        history.save(new TransactionStatusHistory(tx.getId(), null, TransactionStatus.PENDING_ACCEPTANCE, actorId, "created", now));
        audit.log(actorId, "TX_CREATED", "Transaction", tx.getId(), tx.getReference());
        notifier.notifyAt("/app/transactions/" + tx.getId(), counterparty.getId(), "Nouvelle demande de transaction / New transaction request",
                "Transaction " + tx.getReference() + " : " + input.amount() + " FCFA. Connectez-vous pour accepter ou refuser.");
        return tx;
    }

    /** Nouvelle version des conditions : la version précédente n'est jamais modifiée. */
    @Transactional
    public Transaction proposeTerms(Long actorId, Long txId, TermsInput input) {
        validateTerms(input);
        Transaction tx = lockAsParty(actorId, txId);
        if (!tx.getStatus().termsEditable()) {
            throw BusinessException.conflict("TERMS_LOCKED", "Terms can no longer be modified");
        }
        TransactionTermsVersion previous = currentTerms(tx);
        Quote quote = quoteFor(previous.getCommissionCategory(), input.amount(), tx.getClientUserId(), tx.getSupplierUserId());
        Instant now = Instant.now(clock);
        int next = tx.getCurrentTermsVersion() + 1;
        TransactionTermsVersion v = terms.save(buildTerms(tx.getId(), next, input, actorId, quote, now));
        tx.newTermsVersion(next, now);
        acceptFor(tx, v, actorId, now);
        commissions.record(quote, "TRANSACTION", tx.getReference() + "#v" + next);
        TransactionStatus from = tx.getStatus();
        if (from == TransactionStatus.AWAITING_PAYMENT) {
            tx.moveTo(TransactionStatus.PENDING_ACCEPTANCE, now);
        }
        history.save(new TransactionStatusHistory(tx.getId(), from, tx.getStatus(), actorId, "terms v" + next + " proposed", now));
        audit.log(actorId, "TX_TERMS_PROPOSED", "Transaction", tx.getId(), "v" + next);
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.counterpartyOf(actorId), "Conditions modifiées / Terms changed",
                "Transaction " + tx.getReference() + " : nouvelles conditions à valider.");
        return tx;
    }

    /** Acceptation d'une version précise : empêche d'accepter des conditions modifiées entre-temps. */
    @Transactional
    public Transaction accept(Long actorId, Long txId, int versionNo) {
        Transaction tx = lockAsParty(actorId, txId);
        if (tx.getStatus() != TransactionStatus.PENDING_ACCEPTANCE) {
            throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Nothing to accept");
        }
        if (versionNo != tx.getCurrentTermsVersion()) {
            throw BusinessException.conflict("TERMS_VERSION_OUTDATED", "The terms have changed, please review them again");
        }
        guard.requireEligible(actorId, tx.isSupplier(actorId));
        TransactionTermsVersion v = currentTerms(tx);
        Instant now = Instant.now(clock);
        acceptFor(tx, v, actorId, now);
        if (v.acceptedByBoth()) {
            TransactionStatus from = tx.moveTo(TransactionStatus.AWAITING_PAYMENT, now);
            history.save(new TransactionStatusHistory(tx.getId(), from, TransactionStatus.AWAITING_PAYMENT, actorId,
                    "terms v" + versionNo + " accepted by both parties", now));
            notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getClientUserId(), "Transaction acceptée / Transaction accepted",
                    "Transaction " + tx.getReference() + " : vous pouvez procéder au paiement de " + v.getClientTotal() + " FCFA.");
        }
        audit.log(actorId, "TX_TERMS_ACCEPTED", "Transaction", tx.getId(), "v" + versionNo);
        return tx;
    }

    @Transactional
    public Transaction refuse(Long actorId, Long txId, String reason) {
        Transaction tx = lockAsParty(actorId, txId);
        if (tx.getStatus() != TransactionStatus.PENDING_ACCEPTANCE) {
            throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Cannot refuse at this stage");
        }
        if (currentTerms(tx).getProposedByUserId().equals(actorId)) {
            throw BusinessException.badRequest("CANNOT_REFUSE_OWN_PROPOSAL", "Use cancel to withdraw your own proposal");
        }
        transition(tx, TransactionStatus.REFUSED, actorId, reason);
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.counterpartyOf(actorId), "Transaction refusée / Transaction refused", tx.getReference());
        return tx;
    }

    /** Annulation possible uniquement avant paiement. Après paiement : procédure de litige. */
    @Transactional
    public Transaction cancel(Long actorId, Long txId, String reason) {
        Transaction tx = lockAsParty(actorId, txId);
        if (!tx.getStatus().termsEditable()) {
            throw BusinessException.conflict("CANCEL_NOT_ALLOWED", "Cancellation after payment requires a dispute or agreement");
        }
        transition(tx, TransactionStatus.CANCELLED, actorId, reason);
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.counterpartyOf(actorId), "Transaction annulée / Transaction cancelled", tx.getReference());
        return tx;
    }

    // ---------- Paiement (appelé par payment-integration après confirmation vérifiée) ----------

    @Transactional
    public void markFunded(Long txId, String providerCode, String paymentRef) {
        Transaction tx = transactions.lockById(txId).orElseThrow();
        if (tx.getStatus() != TransactionStatus.AWAITING_PAYMENT) {
            throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Transaction is not awaiting payment");
        }
        funds.recordFunding(tx, currentTerms(tx), providerCode, paymentRef);
        transition(tx, TransactionStatus.FUNDED, null, "payment " + paymentRef + " confirmed by provider");
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getSupplierUserId(), "Paiement sécurisé reçu / Secured payment received",
                "Transaction " + tx.getReference() + " : le paiement est confirmé, vous pouvez expédier.");
    }

    // ---------- Livraison ----------

    @Transactional
    public Transaction ship(Long actorId, Long txId, String note) {
        Transaction tx = lockAsParty(actorId, txId);
        if (!tx.isSupplier(actorId)) {
            throw BusinessException.forbidden("SUPPLIER_ONLY", "Only the supplier can confirm shipment");
        }
        if (tx.getStatus() != TransactionStatus.FUNDED) {
            throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Shipment can only be confirmed after payment");
        }
        DeliveryMode mode = modeOf(tx);
        if (mode.requiresShippingProof() && !hasShippingProof(tx)) {
            throw BusinessException.unprocessable("SHIPPING_PROOF_REQUIRED",
                    "Upload a photo of the shipping receipt and of the parcel before confirming shipment");
        }
        Instant now = Instant.now(clock);
        transition(tx, TransactionStatus.SHIPPED, actorId, "shipped");
        deliveryEvents.save(new DeliveryEvent(tx.getId(), "SHIPPED", actorId, note, now));
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getClientUserId(), "Expédition confirmée / Shipment confirmed", tx.getReference());
        return tx;
    }

    /** Le client génère le code de remise et le communique au fournisseur au moment de la remise. */
    @Transactional
    public String issueHandoverCode(Long actorId, Long txId) {
        Transaction tx = lockAsParty(actorId, txId);
        if (!tx.isClient(actorId)) {
            throw BusinessException.forbidden("CLIENT_ONLY", "Only the client can generate the handover code");
        }
        if (tx.getStatus() != TransactionStatus.FUNDED && tx.getStatus() != TransactionStatus.SHIPPED) {
            throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Handover code not available at this stage");
        }
        Instant now = Instant.now(clock);
        handoverOtps.findFirstByTransactionIdAndConsumedAtIsNullOrderByCreatedAtDesc(tx.getId()).ifPresent(o -> o.invalidate(now));
        String code = Hashing.numericCode(6);
        handoverOtps.save(new HandoverOtp(tx.getId(), Hashing.sha256Hex(tx.getId() + ":handover:" + code), now,
                now.plusSeconds(HANDOVER_OTP_HOURS * 3600L)));
        deliveryEvents.save(new DeliveryEvent(tx.getId(), "HANDOVER_OTP_ISSUED", actorId, null, now));
        return code;
    }

    /** Le fournisseur saisit le code reçu du client : vaut confirmation de réception par le client. */
    @Transactional(noRollbackFor = BusinessException.class)
    public Transaction confirmHandover(Long actorId, Long txId, String code) {
        Transaction tx = lockAsParty(actorId, txId);
        if (!tx.isSupplier(actorId)) {
            throw BusinessException.forbidden("SUPPLIER_ONLY", "Only the supplier enters the handover code");
        }
        // État vérifié AVANT le code : un litige ou une transaction close ne doit ni consommer ni tester le code.
        if (tx.getStatus() != TransactionStatus.FUNDED && tx.getStatus() != TransactionStatus.SHIPPED) {
            throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Handover not possible at this stage");
        }
        if (tx.getStatus() == TransactionStatus.FUNDED && modeOf(tx).requiresShippingProof()) {
            throw BusinessException.unprocessable("SHIPPING_PROOF_REQUIRED", "Confirm the shipment with its proofs first");
        }
        Instant now = Instant.now(clock);
        HandoverOtp otp = handoverOtps.findFirstByTransactionIdAndConsumedAtIsNullOrderByCreatedAtDesc(tx.getId())
                .filter(o -> o.usable(now, HANDOVER_OTP_MAX_ATTEMPTS))
                .orElseThrow(() -> BusinessException.badRequest("HANDOVER_CODE_INVALID", "Invalid or expired code"));
        if (!Hashing.constantTimeEquals(otp.getCodeHash(), Hashing.sha256Hex(tx.getId() + ":handover:" + code))) {
            otp.failed();
            throw BusinessException.badRequest("HANDOVER_CODE_INVALID", "Invalid or expired code");
        }
        otp.consume(now);
        if (tx.getStatus() == TransactionStatus.FUNDED) {
            transition(tx, TransactionStatus.SHIPPED, actorId, "hand delivery");
        }
        deliveryEvents.save(new DeliveryEvent(tx.getId(), "HANDOVER_CONFIRMED", actorId, null, now));
        markReceived(tx, actorId, "handover code validated", now);
        return tx;
    }

    @Transactional
    public Transaction confirmReceipt(Long actorId, Long txId) {
        Transaction tx = lockAsParty(actorId, txId);
        if (!tx.isClient(actorId)) {
            throw BusinessException.forbidden("CLIENT_ONLY", "Only the client can confirm receipt");
        }
        Instant now = Instant.now(clock);
        deliveryEvents.save(new DeliveryEvent(tx.getId(), "RECEIVED", actorId, null, now));
        markReceived(tx, actorId, "receipt confirmed by client", now);
        return tx;
    }

    // ---------- Preuves de livraison (photos) ----------

    /**
     * Le fournisseur / l'entreprise dépose une photo de preuve. Règles selon le mode de livraison :
     * <ul>
     *   <li>SHIPPING_RECEIPT, PARCEL : modes Expédition et Importation, avant ou après la confirmation d'expédition ;</li>
     *   <li>ARRIVAL : mode Importation, colis expédié, avec un message « colis arrivé » obligatoire ;</li>
     *   <li>WITH_CLIENT : livraison par le fournisseur ou remise en main propre ; vaut réception (le délai de
     *       sécurité court, le client garde la possibilité d'ouvrir un litige pendant ce délai).</li>
     * </ul>
     */
    @Transactional
    public DeliveryProof addProof(Long actorId, Long txId, DeliveryProof.Kind kind, String note, String filename, byte[] data) {
        Transaction tx = lockAsParty(actorId, txId);
        if (!tx.isSupplier(actorId)) {
            throw BusinessException.forbidden("SUPPLIER_ONLY", "Only the supplier can add delivery proofs");
        }
        DeliveryMode mode = modeOf(tx);
        TransactionStatus st = tx.getStatus();
        String text = note == null || note.isBlank() ? null : note.strip();
        if (text != null && text.length() > 500) {
            throw BusinessException.badRequest("NOTE_TOO_LONG", "Message too long");
        }
        switch (kind) {
            case SHIPPING_RECEIPT, PARCEL -> {
                if (!mode.requiresShippingProof()) {
                    throw BusinessException.unprocessable("PROOF_NOT_FOR_MODE", "This proof does not apply to this delivery mode");
                }
                if (st != TransactionStatus.FUNDED && st != TransactionStatus.SHIPPED) {
                    throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Proofs cannot be added at this stage");
                }
            }
            case ARRIVAL -> {
                if (mode != DeliveryMode.IMPORT) {
                    throw BusinessException.unprocessable("PROOF_NOT_FOR_MODE", "Arrival applies to imports only");
                }
                if (st != TransactionStatus.SHIPPED) {
                    throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Confirm the shipment before the arrival");
                }
                if (text == null) {
                    throw BusinessException.badRequest("ARRIVAL_MESSAGE_REQUIRED", "Write the arrival message for the client");
                }
            }
            case WITH_CLIENT -> {
                if (!mode.handDelivered()) {
                    throw BusinessException.unprocessable("PROOF_NOT_FOR_MODE", "This proof does not apply to this delivery mode");
                }
                if (st != TransactionStatus.FUNDED && st != TransactionStatus.SHIPPED) {
                    throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Delivery cannot be declared at this stage");
                }
            }
        }
        if (proofs.countByTransactionId(tx.getId()) >= MAX_PROOFS) {
            throw BusinessException.unprocessable("TOO_MANY_PROOFS", "Maximum number of proofs reached");
        }
        // Type lu dans les octets (JPEG, PNG, WebP) et taille contrôlée avant tout envoi vers le stockage.
        if (data != null && data.length > props.storage().maxUploadBytes()) {
            throw BusinessException.badRequest("PROOF_TOO_LARGE", "Photo too large");
        }
        String type = FileValidator.detectImageType(data, props.storage().maxUploadBytes());

        Instant now = Instant.now(clock);
        String key = "delivery/" + tx.getId() + "/" + UUID.randomUUID();
        storage.putEncrypted(key, data);
        deleteIfRolledBack(key);
        DeliveryProof proof = proofs.save(new DeliveryProof(tx.getId(), kind, text, key, FileValidator.safeFilename(filename),
                type, data.length, Hashing.sha256Hex(data), actorId, now));
        audit.log(actorId, "TX_PROOF_ADDED", "Transaction", tx.getId(), kind + " proof=" + proof.getId());

        switch (kind) {
            case SHIPPING_RECEIPT, PARCEL ->
                    deliveryEvents.save(new DeliveryEvent(tx.getId(), "PROOF_" + kind.name(), actorId, null, now));
            case ARRIVAL -> {
                deliveryEvents.save(new DeliveryEvent(tx.getId(), "ARRIVED", actorId, text, now));
                notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getClientUserId(), "Colis arrivé / Parcel arrived", tx.getReference() + " : " + text
                        + "\nLa photo du colis est disponible dans la transaction. Confirmez la réception une fois le colis en main.");
            }
            case WITH_CLIENT -> {
                if (st == TransactionStatus.FUNDED) {
                    transition(tx, TransactionStatus.SHIPPED, actorId, "delivered by supplier");
                }
                deliveryEvents.save(new DeliveryEvent(tx.getId(), "DELIVERED_WITH_PHOTO", actorId, text, now));
                markReceived(tx, actorId, "delivery photo with the client provided by the supplier", now);
                notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getClientUserId(), "Remise déclarée avec photo / Delivery declared with photo",
                        tx.getReference() + " : le fournisseur a déclaré vous avoir remis le colis (photo jointe dans la "
                                + "transaction). Si ce n'est pas le cas, ouvrez un litige avant la fin du délai de sécurité de "
                                + props.transaction().securityWindowHours() + " h.");
            }
        }
        return proof;
    }

    /** Le fournisseur demande au client de confirmer la réception dans son compte (sans photo de remise). */
    @Transactional
    public Transaction requestReceiptConfirmation(Long actorId, Long txId) {
        Transaction tx = lockAsParty(actorId, txId);
        if (!tx.isSupplier(actorId)) {
            throw BusinessException.forbidden("SUPPLIER_ONLY", "Only the supplier can ask for a receipt confirmation");
        }
        if (tx.getStatus() != TransactionStatus.SHIPPED) {
            throw BusinessException.conflict("INVALID_TRANSACTION_STATE", "Confirm the shipment first");
        }
        Instant now = Instant.now(clock);
        boolean recent = deliveryEvents.findByTransactionIdOrderByCreatedAtAsc(tx.getId()).stream()
                .anyMatch(e -> "RECEIPT_REQUESTED".equals(e.getEventType())
                        && e.getCreatedAt().isAfter(now.minusSeconds(RECEIPT_REQUEST_COOLDOWN_SECONDS)));
        if (recent) {
            throw BusinessException.conflict("RECEIPT_ALREADY_REQUESTED", "The client was already asked recently");
        }
        deliveryEvents.save(new DeliveryEvent(tx.getId(), "RECEIPT_REQUESTED", actorId, null, now));
        audit.log(actorId, "TX_RECEIPT_REQUESTED", "Transaction", tx.getId(), null);
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getClientUserId(), "Confirmez la réception / Please confirm receipt",
                tx.getReference() + " : le fournisseur indique que le colis vous a été remis. Connectez-vous à votre compte "
                        + "pour confirmer la réception, ou ouvrez un litige si vous ne l'avez pas reçu.");
        return tx;
    }

    @Transactional(readOnly = true)
    public List<DeliveryProof> proofs(Long userId, boolean canReadAll, Long txId) {
        Transaction tx = getAsParty(userId, txId, canReadAll);
        return proofs.findByTransactionIdOrderByIdAsc(tx.getId());
    }

    /** Lecture d'une photo de preuve : parties à la transaction ou personnel TX_READ_ALL (consultation journalisée). */
    @Transactional
    public FileContent proofFile(Long userId, boolean canReadAll, Long txId, Long proofId) {
        Transaction tx = getAsParty(userId, txId, canReadAll);
        DeliveryProof p = proofs.findById(proofId).filter(x -> x.getTransactionId().equals(tx.getId()))
                .orElseThrow(() -> BusinessException.notFound("PROOF_NOT_FOUND", "Not found"));
        if (!tx.isParty(userId)) {
            audit.log(userId, "TX_PROOF_READ", "DeliveryProof", proofId, "tx=" + txId);
        }
        String ext = switch (p.getContentType()) {
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            default -> ".jpg";
        };
        String name = tx.getReference() + "-" + p.getKind().toLowerCase().replace('_', '-') + "-" + p.getId() + ext;
        return new FileContent(name, p.getContentType(), storage.getDecrypted(p.getStorageKey()));
    }

    private boolean hasShippingProof(Transaction tx) {
        return proofs.existsByTransactionIdAndKind(tx.getId(), DeliveryProof.Kind.SHIPPING_RECEIPT.name())
                && proofs.existsByTransactionIdAndKind(tx.getId(), DeliveryProof.Kind.PARCEL.name());
    }

    private DeliveryMode modeOf(Transaction tx) {
        return DeliveryMode.valueOf(currentTerms(tx).getDeliveryMode());
    }

    /** Si la transaction base de données échoue, l'objet déjà envoyé au stockage est supprimé (pas d'orphelin). */
    private void deleteIfRolledBack(String key) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    try {
                        storage.delete(key);
                    } catch (RuntimeException e) {
                        org.slf4j.LoggerFactory.getLogger(TransactionService.class)
                                .warn("Could not delete rolled-back delivery proof: {}", e.getMessage());
                    }
                }
            }
        });
    }

    private void markReceived(Transaction tx, Long actorId, String comment, Instant now) {
        TransactionStatus from = tx.getStatus();
        Instant eligible = now.plusSeconds(props.transaction().securityWindowHours() * 3600L);
        tx.markReceived(now, eligible);
        history.save(new TransactionStatusHistory(tx.getId(), from, TransactionStatus.RECEIVED, actorId,
                comment + "; release eligible at " + eligible, now));
        audit.log(actorId, "TX_RECEIVED", "Transaction", tx.getId(), null);
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getSupplierUserId(), "Réception confirmée / Receipt confirmed",
                tx.getReference() + " : délai de sécurité de " + props.transaction().securityWindowHours() + " h en cours.");
    }

    // ---------- Libération automatique ----------

    /**
     * Libère une transaction dont le délai de sécurité est écoulé.
     * Double contrôle : statut RECEIVED (un litige fait passer en DISPUTED) ET absence de litige ouvert.
     */
    @Transactional
    public boolean releaseIfEligible(Long txId) {
        Transaction tx = transactions.lockById(txId).orElseThrow();
        Instant now = Instant.now(clock);
        if (tx.getStatus() != TransactionStatus.RECEIVED || tx.getReleaseEligibleAt() == null
                || tx.getReleaseEligibleAt().isAfter(now)) {
            return false;
        }
        if (disputes.existsByTransactionIdAndStatus(tx.getId(), Dispute.Status.OPEN.name())) {
            return false;
        }
        funds.release(tx, currentTerms(tx), null);
        transition(tx, TransactionStatus.COMPLETED, null, "automatic release after security window");
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getSupplierUserId(), "Fonds libérés / Funds released",
                tx.getReference() + " : " + currentTerms(tx).getSupplierNet() + " FCFA crédités sur votre solde disponible.");
        return true;
    }

    // ---------- Litiges ----------

    @Transactional
    public Dispute openDispute(Long actorId, Long txId, String reason) {
        Transaction tx = lockAsParty(actorId, txId);
        if (!tx.getStatus().disputeAllowed()) {
            throw BusinessException.conflict("DISPUTE_NOT_ALLOWED", "A dispute cannot be opened at this stage");
        }
        Instant now = Instant.now(clock);
        Dispute d = disputes.save(new Dispute(tx.getId(), actorId, reason, now));
        transition(tx, TransactionStatus.DISPUTED, actorId, "dispute opened: automatic release suspended");
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getClientUserId(), "Litige ouvert / Dispute opened", tx.getReference());
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getSupplierUserId(), "Litige ouvert / Dispute opened", tx.getReference());
        return d;
    }

    @Transactional
    public Dispute decideDispute(Long agentId, Long disputeId, Dispute.DecisionType type, String reason,
                                 long clientRefund, long supplierAmount, long platformAmount) {
        Dispute d = disputes.findById(disputeId).orElseThrow(() -> BusinessException.notFound("DISPUTE_NOT_FOUND", "Not found"));
        Transaction tx = transactions.lockById(d.getTransactionId()).orElseThrow();
        if (tx.isParty(agentId)) {
            throw BusinessException.forbidden("SEPARATION_OF_DUTIES", "A party cannot decide its own dispute");
        }
        if (!d.isOpen() || tx.getStatus() != TransactionStatus.DISPUTED) {
            throw BusinessException.conflict("DISPUTE_NOT_OPEN", "Dispute already decided");
        }
        if (clientRefund < 0 || supplierAmount < 0 || platformAmount < 0) {
            throw BusinessException.badRequest("INVALID_SPLIT", "Amounts must be positive or zero");
        }
        TransactionTermsVersion t = currentTerms(tx);
        if (clientRefund + supplierAmount + platformAmount != t.getClientTotal()) {
            throw BusinessException.badRequest("INVALID_SPLIT", "The split must equal the blocked amount " + t.getClientTotal());
        }
        Instant now = Instant.now(clock);
        d.decide(type, reason, clientRefund, supplierAmount, platformAmount, agentId, now);
        funds.settleDispute(tx, t, clientRefund, supplierAmount, platformAmount, agentId);
        transition(tx, clientRefund > 0 ? TransactionStatus.REFUNDED : TransactionStatus.COMPLETED, agentId,
                "dispute decided: " + type);
        audit.log(agentId, "DISPUTE_DECIDED", "Dispute", d.getId(),
                type + " refund=" + clientRefund + " supplier=" + supplierAmount + " platform=" + platformAmount);
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getClientUserId(), "Décision de litige / Dispute decision", tx.getReference() + " : " + reason);
        notifier.notifyAt("/app/transactions/" + tx.getId(), tx.getSupplierUserId(), "Décision de litige / Dispute decision", tx.getReference() + " : " + reason);
        return d;
    }

    // ---------- Lecture ----------

    @Transactional(readOnly = true)
    public Page<Transaction> mine(Long userId, Pageable pageable) {
        return transactions.findForUser(userId, pageable);
    }

    @Transactional(readOnly = true)
    public Transaction getAsParty(Long userId, Long txId, boolean canReadAll) {
        Transaction tx = transactions.findById(txId)
                .orElseThrow(() -> BusinessException.notFound("TRANSACTION_NOT_FOUND", "Not found"));
        if (!canReadAll && !tx.isParty(userId)) {
            throw BusinessException.notFound("TRANSACTION_NOT_FOUND", "Not found"); // pas de fuite d'existence
        }
        return tx;
    }

    public TransactionTermsVersion currentTerms(Transaction tx) {
        return terms.findByTransactionIdAndVersionNo(tx.getId(), tx.getCurrentTermsVersion()).orElseThrow();
    }

    /**
     * Transaction verrouillée (écriture) pour lancer son paiement : deux demandes simultanées sont traitées l'une après
     * l'autre, la seconde voit donc le paiement en cours de la première (pas de double débit du client).
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Transaction lockAsPartyForPayment(Long userId, Long txId) {
        return lockAsParty(userId, txId);
    }

    // ---------- Interne ----------

    private Transaction lockAsParty(Long actorId, Long txId) {
        Transaction tx = transactions.lockById(txId)
                .orElseThrow(() -> BusinessException.notFound("TRANSACTION_NOT_FOUND", "Not found"));
        if (!tx.isParty(actorId)) {
            throw BusinessException.notFound("TRANSACTION_NOT_FOUND", "Not found");
        }
        return tx;
    }

    private void transition(Transaction tx, TransactionStatus to, Long actorId, String comment) {
        Instant now = Instant.now(clock);
        TransactionStatus from = tx.moveTo(to, now);
        history.save(new TransactionStatusHistory(tx.getId(), from, to, actorId, comment, now));
        audit.log(actorId, "TX_" + to.name(), "Transaction", tx.getId(), comment);
    }

    private void acceptFor(Transaction tx, TransactionTermsVersion v, Long userId, Instant now) {
        if (tx.isClient(userId)) {
            v.acceptAsClient(now);
        } else {
            v.acceptAsSupplier(now);
        }
    }

    private static TransactionTermsVersion buildTerms(Long txId, int versionNo, TermsInput in, Long proposer, Quote q,
                                                      Instant now) {
        var r = q.result();
        return new TransactionTermsVersion(txId, versionNo, in.amount(), in.description().trim(), in.deliveryMode(),
                in.shippingDelayDays(), proposer, q.rule().getId(), q.rule().getCategory(), q.rule().getRuleVersion(),
                q.rule().getRatePercent(), r.total(), r.payerPart(), r.payeePart(), r.payerTotal(), r.payeeNet(), now);
    }

    private static void validateTerms(TermsInput in) {
        if (in.amount() <= 0) {
            throw BusinessException.badRequest("INVALID_AMOUNT", "Amount must be positive");
        }
        if (in.deliveryMode() == DeliveryMode.PARTNER_COURIER) {
            throw BusinessException.unprocessable("DELIVERY_MODE_NOT_AVAILABLE", "Partner couriers are planned for a later phase");
        }
        if (in.shippingDelayDays() < 0 || in.shippingDelayDays() > 365) {
            throw BusinessException.badRequest("INVALID_SHIPPING_DELAY", "Invalid shipping delay");
        }
    }

    /** Hypothèse de travail D2 : la catégorie dépend du profil de l'initiateur. */
    static String categoryFor(Transaction.Type type, PartyRole initiatorRole) {
        if (type == Transaction.Type.SERVICE) {
            return "SERVICE_SALE";
        }
        return initiatorRole == PartyRole.CLIENT ? "PURCHASE_BY_CLIENT" : "PURCHASE_BY_SUPPLIER";
    }

    private static String newReference(Instant now) {
        return "TX-" + REF_DATE.format(now) + "-" + Hashing.alnumCode(8);
    }
}
