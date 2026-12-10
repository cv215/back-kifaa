package com.kifaa.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kifaa.adminconfig.service.ConfigChangeService;
import com.kifaa.commission.service.CommissionService;
import com.kifaa.commission.service.FeeService;
import com.kifaa.dispute.Dispute;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.identityaccess.service.StaffAdminService;
import com.kifaa.identityaccess.web.AuthDtos.RegisterRequest;
import com.kifaa.ledger.domain.AccountKind;
import com.kifaa.ledger.service.LedgerService;
import com.kifaa.payment.provider.PaymentProviderAdapter.Outcome;
import com.kifaa.payment.service.PaymentService;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.domain.TransactionStatus;
import com.kifaa.transaction.domain.TransactionTermsVersion.DeliveryMode;
import com.kifaa.transaction.repository.TransactionRepository;
import com.kifaa.transaction.service.TransactionService;
import com.kifaa.transaction.service.TransactionService.PartyRole;
import com.kifaa.transaction.service.TransactionService.TermsInput;
import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Parcours complet sur une vraie base MySQL (Testcontainers), en environnement SANDBOX.
 * Vérifie les critères obligatoires du CDC : pas de double crédit, pas de libération pendant un litige,
 * écritures équilibrées, séparation des tâches.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class SecuredPurchaseFlowIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withDatabaseName("kifaa")
            .withCommand("--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired AuthService auth;
    @Autowired UserRepository users;
    @Autowired TransactionService transactions;
    @Autowired TransactionRepository txRepo;
    @Autowired PaymentService payments;
    @Autowired LedgerService ledger;
    @Autowired StaffAdminService staff;
    @Autowired CommissionService commissions;
    @Autowired ConfigChangeService changes;
    @Autowired com.kifaa.kyc.service.KycService kyc;

    /** Stockage objet remplacé par une mémoire locale : les tests ne dépendent pas d'un MinIO en marche. */
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.kifaa.document.StorageService storage;
    private final java.util.Map<String, byte[]> objects = new java.util.concurrent.ConcurrentHashMap<>();

    @org.junit.jupiter.api.BeforeEach
    void memoryStorage() {
        org.mockito.Mockito.doAnswer(i -> objects.put(i.getArgument(0), i.getArgument(1))).when(storage)
                .putEncrypted(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.when(storage.getDecrypted(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(i -> objects.get(i.<String>getArgument(0)));
        org.mockito.Mockito.doAnswer(i -> objects.remove(i.<String>getArgument(0))).when(storage)
                .delete(org.mockito.ArgumentMatchers.anyString());
    }

    private Long newVerifiedUser(String tag) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var t = auth.register(new RegisterRequest(User.AccountType.INDIVIDUAL, "Test", tag, "+2376" + (10000000 + Math.abs(suffix.hashCode() % 89999999)),
                "CM", "Douala", tag + suffix + "@example.test", "Password123", "fr", null, null, "dev-" + suffix, null, true), "127.0.0.1", "it");
        User u = users.findById(t.user().id()).orElseThrow();
        u.setEmailVerified(true);
        u.setPhoneVerified(true);
        users.save(u);
        return u.getId();
    }

    @Test
    void wrongProfileDraftCanBeAbandonedToChooseAgain() {
        Long u = newVerifiedUser("kycback");
        Long other = newVerifiedUser("kycother");
        var draft = kyc.start(u, com.kifaa.kyc.domain.IdentityVerification.ProfileType.CLIENT);
        // un autre utilisateur ne peut pas abandonner ce dossier
        assertThatThrownBy(() -> kyc.abandonDraft(other, draft.getId()))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("KYC_NOT_FOUND"));
        kyc.abandonDraft(u, draft.getId());
        assertThat(kyc.current(u)).isNull();
        var supplier = kyc.start(u, com.kifaa.kyc.domain.IdentityVerification.ProfileType.SUPPLIER);
        assertThat(supplier.getProfileType()).isEqualTo(com.kifaa.kyc.domain.IdentityVerification.ProfileType.SUPPLIER);
        assertThat(kyc.current(u).getId()).isEqualTo(supplier.getId());
    }

    private Transaction fundedAndReceived(Long client, Long supplier) {
        String supplierCode = users.findById(supplier).orElseThrow().getUserCode();
        Transaction tx = transactions.create(client, PartyRole.CLIENT, supplierCode, Transaction.Type.PURCHASE,
                new TermsInput(100_000, "Téléphone", DeliveryMode.SUPPLIER_DELIVERY, 3));
        transactions.accept(supplier, tx.getId(), 1);
        var init = payments.payTransaction(client, "key-" + UUID.randomUUID(), tx.getId(), "SANDBOX", null);
        payments.simulate(client, init.payment().getReference(), Outcome.SUCCEEDED);
        // seconde notification : aucun second crédit
        payments.simulate(client, init.payment().getReference(), Outcome.SUCCEEDED);
        transactions.ship(supplier, tx.getId(), "colis remis au transporteur");
        transactions.confirmReceipt(client, tx.getId());
        return txRepo.findById(tx.getId()).orElseThrow();
    }

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R'};

    private Transaction funded(Long client, Long supplier, DeliveryMode mode) {
        Transaction tx = transactions.create(client, PartyRole.CLIENT, users.findById(supplier).orElseThrow().getUserCode(),
                Transaction.Type.PURCHASE, new TermsInput(100_000, "Colis", mode, 5));
        transactions.accept(supplier, tx.getId(), 1);
        var init = payments.payTransaction(client, "key-" + UUID.randomUUID(), tx.getId(), "SANDBOX", null);
        payments.simulate(client, init.payment().getReference(), Outcome.SUCCEEDED);
        return tx;
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOf(BusinessException.class).extracting("code").isEqualTo(code);
    }

    @Test
    void shippingRequiresReceiptAndParcelPhotosVisibleToClient() {
        Long client = newVerifiedUser("shipc");
        Long supplier = newVerifiedUser("ships");
        Long stranger = newVerifiedUser("shipx");
        Long id = funded(client, supplier, DeliveryMode.SHIPPING).getId();

        assertCode(() -> transactions.ship(supplier, id, null), "SHIPPING_PROOF_REQUIRED");
        assertCode(() -> transactions.addProof(client, id, com.kifaa.delivery.DeliveryProof.Kind.PARCEL, null, "p.png", PNG), "SUPPLIER_ONLY");
        assertCode(() -> transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.WITH_CLIENT, null, "p.png", PNG), "PROOF_NOT_FOR_MODE");
        assertCode(() -> transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.PARCEL, null, "x.png",
                "not an image".getBytes()), "PHOTO_TYPE_NOT_ALLOWED");

        transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.SHIPPING_RECEIPT, null, "recu.png", PNG);
        assertCode(() -> transactions.ship(supplier, id, null), "SHIPPING_PROOF_REQUIRED");
        transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.PARCEL, null, "colis.png", PNG);
        transactions.ship(supplier, id, "LT-123");
        assertThat(txRepo.findById(id).orElseThrow().getStatus()).isEqualTo(TransactionStatus.SHIPPED);

        var list = transactions.proofs(client, false, id);
        assertThat(list).hasSize(2);
        assertThat(transactions.proofFile(client, false, id, list.get(0).getId()).data()).isEqualTo(PNG);
        assertCode(() -> transactions.proofs(stranger, false, id), "TRANSACTION_NOT_FOUND");
        assertCode(() -> transactions.proofFile(stranger, false, id, list.get(0).getId()), "TRANSACTION_NOT_FOUND");
        // le personnel autorisé (TX_READ_ALL) peut consulter
        assertThat(transactions.proofFile(stranger, true, id, list.get(0).getId()).data()).isEqualTo(PNG);

        transactions.requestReceiptConfirmation(supplier, id);
        assertCode(() -> transactions.requestReceiptConfirmation(supplier, id), "RECEIPT_ALREADY_REQUESTED");
        assertCode(() -> transactions.requestReceiptConfirmation(client, id), "SUPPLIER_ONLY");
    }

    @Test
    void importNeedsArrivalMessageAndPhoto() {
        Long client = newVerifiedUser("impc");
        Long supplier = newVerifiedUser("imps");
        Long id = funded(client, supplier, DeliveryMode.IMPORT).getId();
        assertCode(() -> transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.ARRIVAL, "Arrivé", "a.png", PNG),
                "INVALID_TRANSACTION_STATE");
        transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.SHIPPING_RECEIPT, null, "r.png", PNG);
        transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.PARCEL, null, "c.png", PNG);
        transactions.ship(supplier, id, null);
        assertCode(() -> transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.ARRIVAL, "  ", "a.png", PNG),
                "ARRIVAL_MESSAGE_REQUIRED");
        transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.ARRIVAL, "Votre colis est arrivé à Douala", "a.png", PNG);
        assertThat(transactions.proofs(client, false, id)).extracting("kind").containsExactly("SHIPPING_RECEIPT", "PARCEL", "ARRIVAL");
        transactions.confirmReceipt(client, id);
        assertThat(txRepo.findById(id).orElseThrow().getStatus()).isEqualTo(TransactionStatus.RECEIVED);
    }

    @Test
    void handDeliveryPhotoWithClientMarksReceivedAndDisputeStaysPossible() {
        Long client = newVerifiedUser("handc");
        Long supplier = newVerifiedUser("hands");
        Long id = funded(client, supplier, DeliveryMode.HAND_DELIVERY).getId();
        assertCode(() -> transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.PARCEL, null, "p.png", PNG), "PROOF_NOT_FOR_MODE");
        transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.WITH_CLIENT, null, "remise.png", PNG);
        assertThat(txRepo.findById(id).orElseThrow().getStatus()).isEqualTo(TransactionStatus.RECEIVED);
        transactions.openDispute(client, id, "Ce n'est pas moi sur la photo");
        assertThat(txRepo.findById(id).orElseThrow().getStatus()).isEqualTo(TransactionStatus.DISPUTED);
        // plus aucune preuve ni remise possible pendant le litige
        assertCode(() -> transactions.addProof(supplier, id, com.kifaa.delivery.DeliveryProof.Kind.WITH_CLIENT, null, "r.png", PNG),
                "INVALID_TRANSACTION_STATE");
    }

    @Test
    void handoverCodeIsNotConsumedOnceDisputed() {
        Long client = newVerifiedUser("hoc");
        Long supplier = newVerifiedUser("hos");
        Long id = funded(client, supplier, DeliveryMode.SUPPLIER_DELIVERY).getId();
        transactions.ship(supplier, id, null);
        String code = transactions.issueHandoverCode(client, id);
        transactions.openDispute(client, id, "Retard");
        assertCode(() -> transactions.confirmHandover(supplier, id, code), "INVALID_TRANSACTION_STATE");
        assertThat(txRepo.findById(id).orElseThrow().getStatus()).isEqualTo(TransactionStatus.DISPUTED);
    }

    @Test
    void fullSecuredPurchaseIsBalancedAndNeverDoubleCredited() {
        Long client = newVerifiedUser("client");
        Long supplier = newVerifiedUser("supplier");
        long platformBefore = ledger.balanceOf("PLATFORM_COMMISSION:SANDBOX");

        Transaction tx = fundedAndReceived(client, supplier);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.RECEIVED);
        assertThat(ledger.userBalance(client, AccountKind.USER_BLOCKED)).isEqualTo(102_500);

        assertThat(transactions.releaseIfEligible(tx.getId())).isTrue();   // délai = 0 h en profil test
        assertThat(transactions.releaseIfEligible(tx.getId())).isFalse();  // pas de seconde libération

        assertThat(txRepo.findById(tx.getId()).orElseThrow().getStatus()).isEqualTo(TransactionStatus.COMPLETED);
        assertThat(ledger.userBalance(client, AccountKind.USER_BLOCKED)).isZero();
        assertThat(ledger.userBalance(supplier, AccountKind.USER_AVAILABLE)).isEqualTo(97_500);
        assertThat(ledger.balanceOf("PLATFORM_COMMISSION:SANDBOX") - platformBefore).isEqualTo(5_000);
        assertThat(ledger.globalImbalance()).isZero();
    }

    @Test
    void openDisputeSuspendsReleaseAndAgentSplitIsApplied() {
        Long client = newVerifiedUser("client");
        Long supplier = newVerifiedUser("supplier");
        Transaction tx = fundedAndReceived(client, supplier);

        Dispute d = transactions.openDispute(client, tx.getId(), "Produit non conforme");
        assertThat(transactions.releaseIfEligible(tx.getId())).isFalse();
        assertThat(ledger.userBalance(supplier, AccountKind.USER_AVAILABLE)).isZero();

        // un agent de litiges (personnel) décide : la répartition doit égaler le montant bloqué
        Long agent = staff.createStaff(null, "agent" + UUID.randomUUID().toString().substring(0, 6) + "@kifaa.test",
                "+2376" + (20000000 + (int) (Math.random() * 9_000_000)), "Agent", "Litiges", Set.of("DISPUTE_AGENT")).id();
        assertThatThrownBy(() -> transactions.decideDispute(agent, d.getId(), Dispute.DecisionType.PARTIAL_REFUND,
                "split invalide", 50_000, 50_000, 0)).isInstanceOf(BusinessException.class);
        transactions.decideDispute(agent, d.getId(), Dispute.DecisionType.PARTIAL_REFUND, "Remboursement partiel motivé",
                52_500, 47_500, 2_500);

        assertThat(ledger.userBalance(client, AccountKind.USER_AVAILABLE)).isEqualTo(52_500);
        assertThat(ledger.userBalance(supplier, AccountKind.USER_AVAILABLE)).isEqualTo(47_500);
        assertThat(ledger.userBalance(client, AccountKind.USER_BLOCKED)).isZero();
        assertThat(txRepo.findById(tx.getId()).orElseThrow().getStatus()).isEqualTo(TransactionStatus.REFUNDED);
        assertThat(ledger.globalImbalance()).isZero();
    }

    @Test
    void paymentInitiationIsIdempotent() {
        Long client = newVerifiedUser("client");
        Long supplier = newVerifiedUser("supplier");
        Transaction tx = transactions.create(client, PartyRole.CLIENT, users.findById(supplier).orElseThrow().getUserCode(),
                Transaction.Type.PURCHASE, new TermsInput(100_000, "Ordinateur", DeliveryMode.HAND_DELIVERY, 1));
        transactions.accept(supplier, tx.getId(), 1);
        String key = "idem-" + UUID.randomUUID();
        var first = payments.payTransaction(client, key, tx.getId(), "SANDBOX", null);
        var second = payments.payTransaction(client, key, tx.getId(), "SANDBOX", null);
        assertThat(second.payment().getReference()).isEqualTo(first.payment().getReference());
    }

    @Test
    void unvalidatedCategoriesAreRefused() {
        Long client = newVerifiedUser("client");
        Long supplier = newVerifiedUser("supplier");
        String clientCode = users.findById(client).orElseThrow().getUserCode();
        assertThatThrownBy(() -> transactions.create(supplier, PartyRole.SUPPLIER, clientCode, Transaction.Type.PURCHASE,
                new TermsInput(1000, "x", DeliveryMode.SUPPLIER_DELIVERY, 1)))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("COMMISSION_RULE_NOT_VALIDATED");
        assertThatThrownBy(() -> payments.deposit(client, "dep-" + UUID.randomUUID(), 1000, "SANDBOX", null))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("FINANCIAL_RULES_NOT_ACTIVE");
    }

    @Test
    void depositBelowMinimumIsRefused() {
        Long client = newVerifiedUser("mindep");
        assertThatThrownBy(() -> payments.deposit(client, "dep-" + UUID.randomUUID(), PaymentService.MIN_DEPOSIT - 1, "SANDBOX", null))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("DEPOSIT_BELOW_MINIMUM");
        assertThatThrownBy(() -> payments.checkDeposit("SANDBOX", 500))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("DEPOSIT_BELOW_MINIMUM");
    }

    @Test
    void requesterCannotApproveOwnSensitiveChange() {
        Long admin1 = staff.createStaff(null, "a1" + UUID.randomUUID().toString().substring(0, 6) + "@kifaa.test",
                "+2376" + (30000000 + (int) (Math.random() * 9_000_000)), "A", "Un", Set.of("ADMIN")).id();
        Long admin2 = staff.createStaff(null, "a2" + UUID.randomUUID().toString().substring(0, 6) + "@kifaa.test",
                "+2376" + (40000000 + (int) (Math.random() * 9_000_000)), "A", "Deux", Set.of("ADMIN")).id();
        var rule = commissions.createDraft(admin1, "SERVICE_SALE", "Vente de service", "Service sale", new BigDecimal("2"),
                new BigDecimal("50"), new BigDecimal("50"), null, "IT");
        var req = changes.request(CommissionService.CHANGE_TYPE, rule.getId(), admin1);
        assertThatThrownBy(() -> changes.decide(req.getId(), true, "self", admin1))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("SEPARATION_OF_DUTIES");
        changes.decide(req.getId(), true, "ok", admin2);
        assertThat(commissions.quote("SERVICE_SALE", 10_000).rule().getId()).isEqualTo(rule.getId());
        changes.deactivate(CommissionService.CHANGE_TYPE, rule.getId(), admin1);
        // Anciennes règles de frais : remplacées par le moteur financier, toute activation refusée.
        assertThatThrownBy(() -> changes.request(FeeService.CHANGE_TYPE, 1L, admin1))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("FEE_RULES_REPLACED");
        assertThatThrownBy(() -> commissions.quote("TRANSFER_BY_CLIENT", 10_000))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("TRANSFER_RULES_REPLACED");
    }
}
