package com.kifaa.transaction.web;

import com.kifaa.delivery.DeliveryEventRepository;
import com.kifaa.delivery.DeliveryProof;
import com.kifaa.dispute.Dispute;
import com.kifaa.dispute.DisputeRepository;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.kyc.service.KycService.FileContent;
import com.kifaa.shared.api.PageResponse;
import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.domain.TransactionTermsVersion;
import com.kifaa.transaction.domain.TransactionTermsVersion.DeliveryMode;
import com.kifaa.transaction.repository.TransactionStatusHistoryRepository;
import com.kifaa.transaction.repository.TransactionTermsVersionRepository;
import com.kifaa.transaction.service.TransactionService;
import com.kifaa.transaction.service.TransactionService.PartyRole;
import com.kifaa.transaction.service.TransactionService.TermsInput;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/transactions")
@Tag(name = "Transactions")
public class TransactionController {

    public record CreateRequest(@NotNull PartyRole myRole, @NotBlank @Size(max = 20) String counterpartyCode,
                                @NotNull Transaction.Type type, @Positive @Max(100_000_000_000L) long amount,
                                @NotBlank @Size(max = 2000) String description, @NotNull DeliveryMode deliveryMode,
                                @Min(0) @Max(365) int shippingDelayDays) {
    }

    public record FeePreviewRequest(@NotNull PartyRole myRole, @NotBlank @Size(max = 20) String counterpartyCode,
                                    @NotNull Transaction.Type type, @Positive @Max(100_000_000_000L) long amount) {
    }

    public record TermsRequest(@Positive @Max(100_000_000_000L) long amount, @NotBlank @Size(max = 2000) String description,
                               @NotNull DeliveryMode deliveryMode, @Min(0) @Max(365) int shippingDelayDays) {
    }

    public record AcceptRequest(@Min(1) int versionNo) {
    }

    public record ReasonRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    public record NoteRequest(@Size(max = 500) String note) {
    }

    public record CodeRequest(@NotBlank @Pattern(regexp = "^[0-9]{6}$") String code) {
    }

    /** Confirmation de réception : elle déclenche la libération des fonds, donc le PIN financier est exigé. */
    public record PinRequest(@NotBlank @Pattern(regexp = "^[0-9]{4,6}$") String pin) {
    }

    public record TermsView(int versionNo, long amount, String description, String deliveryMode, int shippingDelayDays,
                            String proposedByUserCode, Instant clientAcceptedAt, Instant supplierAcceptedAt,
                            String commissionCategory, int commissionRuleVersion, BigDecimal commissionRate,
                            long commissionTotal, long clientFee, long supplierFee, long clientTotal, long supplierNet,
                            Instant createdAt) {
    }

    /** title : description des conditions en vigueur, tronquée (affichage en liste). */
    public record TxSummary(Long id, String reference, String type, String status, String myRole,
                            String counterpartyName, String counterpartyCode, long amount, long myTotal, Instant createdAt,
                            String title, boolean counterpartyPhoto) {
    }

    public record EventView(String kind, String label, String actor, String comment, Instant at) {
    }

    /** Photo de preuve de livraison (les octets se lisent via /proofs/{proofId}). */
    public record ProofView(Long id, String kind, String note, String contentType, long sizeBytes, String uploadedBy,
                            Instant createdAt) {
    }

    public record DisputeView(Long id, String status, String reason, String openedBy, String decisionType,
                              String decisionReason, Long clientRefund, Long supplierAmount, Long platformAmount,
                              Instant createdAt, Instant decidedAt) {
    }

    public record TxDetail(TxSummary summary, String clientCode, String supplierCode, String clientName,
                           String supplierName, TermsView currentTerms, List<TermsView> termsHistory,
                           List<EventView> timeline, List<DisputeView> disputes, Instant releaseEligibleAt,
                           String environment, List<ProofView> proofs) {
    }

    private final TransactionService service;
    private final TransactionTermsVersionRepository terms;
    private final TransactionStatusHistoryRepository history;
    private final DeliveryEventRepository deliveryEvents;
    private final DisputeRepository disputes;
    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final com.kifaa.delivery.DeliveryProofRepository proofRepo;
    private final com.kifaa.identityaccess.service.PinService pins;

    public TransactionController(TransactionService service, TransactionTermsVersionRepository terms,
                                 TransactionStatusHistoryRepository history, DeliveryEventRepository deliveryEvents,
                                 DisputeRepository disputes, UserRepository users, UserProfileRepository profiles,
                                 com.kifaa.delivery.DeliveryProofRepository proofRepo,
                                 com.kifaa.identityaccess.service.PinService pins) {
        this.pins = pins;
        this.service = service;
        this.terms = terms;
        this.history = history;
        this.deliveryEvents = deliveryEvents;
        this.disputes = disputes;
        this.users = users;
        this.profiles = profiles;
        this.proofRepo = proofRepo;
    }

    @GetMapping
    public PageResponse<TxSummary> mine(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        Long me = CurrentUser.id();
        return PageResponse.of(service.mine(me, PageRequest.of(page, Math.min(size, 100))), t -> summary(t, me));
    }

    @GetMapping("/{id}")
    public TxDetail detail(@PathVariable Long id) {
        var me = CurrentUser.get();
        return detail(service.getAsParty(me.id(), id, me.hasPermission("TX_READ_ALL")), me.id());
    }

    /** Frais exacts pour ces deux parties (tarif « documents non validés » compris), avant la création. */
    @PostMapping("/fee-preview")
    public java.util.Map<String, Object> feePreview(@Valid @RequestBody FeePreviewRequest r) {
        var p = service.previewFees(CurrentUser.id(), r.myRole(), r.counterpartyCode(), r.type(), r.amount());
        var q = p.quote();
        var res = q.result();
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("category", q.rule().getCategory());
        m.put("ruleVersion", q.rule().getRuleVersion());
        m.put("ratePercent", q.rule().getRatePercent());
        m.put("amount", res.baseAmount());
        m.put("commissionTotal", res.total());
        m.put("payerFee", res.payerPart());
        m.put("payeeFee", res.payeePart());
        m.put("payerTotal", res.payerTotal());
        m.put("payeeNet", res.payeeNet());
        m.put("clientUnverified", p.clientUnverified());
        m.put("supplierUnverified", p.supplierUnverified());
        return m;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TxDetail create(@Valid @RequestBody CreateRequest r) {
        Long me = CurrentUser.id();
        Transaction tx = service.create(me, r.myRole(), r.counterpartyCode(), r.type(),
                new TermsInput(r.amount(), r.description(), r.deliveryMode(), r.shippingDelayDays()));
        return detail(tx, me);
    }

    @PostMapping("/{id}/terms")
    public TxDetail proposeTerms(@PathVariable Long id, @Valid @RequestBody TermsRequest r) {
        Long me = CurrentUser.id();
        return detail(service.proposeTerms(me, id, new TermsInput(r.amount(), r.description(), r.deliveryMode(),
                r.shippingDelayDays())), me);
    }

    @PostMapping("/{id}/accept")
    public TxDetail accept(@PathVariable Long id, @Valid @RequestBody AcceptRequest r) {
        Long me = CurrentUser.id();
        return detail(service.accept(me, id, r.versionNo()), me);
    }

    @PostMapping("/{id}/refuse")
    public TxDetail refuse(@PathVariable Long id, @Valid @RequestBody ReasonRequest r) {
        Long me = CurrentUser.id();
        return detail(service.refuse(me, id, r.reason()), me);
    }

    @PostMapping("/{id}/cancel")
    public TxDetail cancel(@PathVariable Long id, @Valid @RequestBody ReasonRequest r) {
        Long me = CurrentUser.id();
        return detail(service.cancel(me, id, r.reason()), me);
    }

    @PostMapping("/{id}/ship")
    public TxDetail ship(@PathVariable Long id, @Valid @RequestBody(required = false) NoteRequest r) {
        Long me = CurrentUser.id();
        return detail(service.ship(me, id, r == null ? null : r.note()), me);
    }

    @PostMapping("/{id}/handover-code")
    public Map<String, String> handoverCode(@PathVariable Long id) {
        return Map.of("code", service.issueHandoverCode(CurrentUser.id(), id));
    }

    @PostMapping("/{id}/handover")
    public TxDetail handover(@PathVariable Long id, @Valid @RequestBody CodeRequest r) {
        Long me = CurrentUser.id();
        return detail(service.confirmHandover(me, id, r.code()), me);
    }

    @PostMapping("/{id}/receive")
    public TxDetail receive(@PathVariable Long id, @Valid @RequestBody PinRequest r) {
        Long me = CurrentUser.id();
        pins.verifyPin(me, r.pin());
        return detail(service.confirmReceipt(me, id), me);
    }

    /** Le fournisseur / l'entreprise dépose une photo de preuve (reçu d'expédition, colis, arrivée, remise au client). */
    @PostMapping(value = "/{id}/proofs", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public TxDetail addProof(@PathVariable Long id, @RequestParam("kind") DeliveryProof.Kind kind,
                             @RequestParam(value = "note", required = false) String note,
                             @RequestParam("file") MultipartFile file) throws IOException {
        Long me = CurrentUser.id();
        service.addProof(me, id, kind, note, file.getOriginalFilename(), file.getBytes());
        return detail(service.getAsParty(me, id, false), me);
    }

    /** Photo de preuve : affichage (inline) ou téléchargement (?download=true). Parties et personnel TX_READ_ALL. */
    @GetMapping("/{id}/proofs/{proofId}")
    public ResponseEntity<byte[]> proof(@PathVariable Long id, @PathVariable Long proofId,
                                        @RequestParam(defaultValue = "false") boolean download) {
        var me = CurrentUser.get();
        FileContent f = service.proofFile(me.id(), me.hasPermission("TX_READ_ALL"), id, proofId);
        ContentDisposition cd = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(f.filename()).build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(f.contentType()))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(f.data());
    }

    @PostMapping("/{id}/request-receipt")
    public TxDetail requestReceipt(@PathVariable Long id) {
        Long me = CurrentUser.id();
        return detail(service.requestReceiptConfirmation(me, id), me);
    }

    @PostMapping("/{id}/disputes")
    @ResponseStatus(HttpStatus.CREATED)
    public TxDetail openDispute(@PathVariable Long id, @Valid @RequestBody ReasonRequest r) {
        Long me = CurrentUser.id();
        service.openDispute(me, id, r.reason());
        return detail(service.getAsParty(me, id, false), me);
    }

    // ---------- Assemblage ----------

    public TxSummary summary(Transaction t, Long me) {
        TransactionTermsVersion v = service.currentTerms(t);
        boolean client = t.isClient(me);
        Long other = client ? t.getSupplierUserId() : t.getClientUserId();
        return new TxSummary(t.getId(), t.getReference(), t.getType().name(), t.getStatus().name(),
                t.isParty(me) ? (client ? "CLIENT" : "SUPPLIER") : "OBSERVER", maskedName(other), code(other),
                v.getAmount(), client ? v.getClientTotal() : v.getSupplierNet(), t.getCreatedAt(), shortTitle(v.getDescription()),
                profiles.findByUserId(other).map(UserProfile::hasPhoto).orElse(false));
    }

    private static String shortTitle(String description) {
        if (description == null) {
            return null;
        }
        String firstLine = description.strip().split("\\R", 2)[0];
        return firstLine.length() <= 80 ? firstLine : firstLine.substring(0, 79) + "…";
    }

    private TxDetail detail(Transaction t, Long me) {
        List<TermsView> all = terms.findByTransactionIdOrderByVersionNoAsc(t.getId()).stream().map(this::termsView).toList();
        TermsView current = all.stream().filter(x -> x.versionNo() == t.getCurrentTermsVersion()).findFirst().orElseThrow();
        List<EventView> timeline = new java.util.ArrayList<>();
        history.findByTransactionIdOrderByCreatedAtAsc(t.getId()).forEach(h -> timeline.add(new EventView("STATUS",
                h.getToStatus().name(), code(h.getActorUserId()), h.getComment(), h.getCreatedAt())));
        deliveryEvents.findByTransactionIdOrderByCreatedAtAsc(t.getId()).forEach(e -> timeline.add(new EventView("DELIVERY",
                e.getEventType(), code(e.getActorUserId()), e.getNote(), e.getCreatedAt())));
        timeline.sort(java.util.Comparator.comparing(EventView::at));
        List<DisputeView> ds = disputes.findByTransactionIdOrderByCreatedAtAsc(t.getId()).stream().map(this::disputeView).toList();
        List<ProofView> ps = proofRepo.findByTransactionIdOrderByIdAsc(t.getId()).stream().map(p -> new ProofView(p.getId(),
                p.getKind(), p.getNote(), p.getContentType(), p.getSizeBytes(), code(p.getUploadedBy()), p.getCreatedAt())).toList();
        return new TxDetail(summary(t, me), code(t.getClientUserId()), code(t.getSupplierUserId()),
                maskedName(t.getClientUserId()), maskedName(t.getSupplierUserId()), current, all, timeline, ds,
                t.getReleaseEligibleAt(), t.getEnvironment(), ps);
    }

    public DisputeView disputeView(Dispute d) {
        return new DisputeView(d.getId(), d.getStatus(), d.getReason(), code(d.getOpenedByUserId()), d.getDecisionType(),
                d.getDecisionReason(), d.getClientRefund(), d.getSupplierAmount(), d.getPlatformAmount(), d.getCreatedAt(),
                d.getDecidedAt());
    }

    private TermsView termsView(TransactionTermsVersion v) {
        return new TermsView(v.getVersionNo(), v.getAmount(), v.getDescription(), v.getDeliveryMode(),
                v.getShippingDelayDays(), code(v.getProposedByUserId()), v.getClientAcceptedAt(), v.getSupplierAcceptedAt(),
                v.getCommissionCategory(), v.getCommissionRuleVersion(), v.getCommissionRate(), v.getCommissionTotal(),
                v.getClientFee(), v.getSupplierFee(), v.getClientTotal(), v.getSupplierNet(), v.getCreatedAt());
    }

    private String code(Long userId) {
        return userId == null ? "SYSTEM" : users.findById(userId).map(u -> u.getUserCode()).orElse("?");
    }

    private String maskedName(Long userId) {
        return profiles.findByUserId(userId).map(UserProfile::maskedName).orElse("?");
    }
}
