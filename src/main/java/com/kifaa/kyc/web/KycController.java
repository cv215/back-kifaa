package com.kifaa.kyc.web;

import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.kyc.domain.IdentityDocument;
import com.kifaa.kyc.domain.IdentityVerification;
import com.kifaa.kyc.domain.IdentityVerification.DocumentType;
import com.kifaa.kyc.domain.IdentityVerification.ProfileType;
import com.kifaa.kyc.service.KycService;
import com.kifaa.kyc.service.KycService.FileContent;
import com.kifaa.shared.api.PageResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@Tag(name = "Verifications (KYC/KYB)")
public class KycController {

    public record StartRequest(@NotNull ProfileType profileType) {
    }

    public record SubmitRequest(@Size(max = 100) String rccmNumber, @Size(max = 100) String taxId,
                                @Size(max = 4000) String beneficialOwnersInfo) {
    }

    public record DecisionRequest(@NotNull Boolean approve, @Size(max = 500) String reason) {
    }

    public record DocumentView(Long id, String documentType, String contentType, long sizeBytes, Instant createdAt) {
    }

    public record VerificationView(Long id, Long userId, String profileType, String status, String rejectionReason,
                                   Instant submittedAt, Instant reviewedAt, Set<DocumentType> requiredDocuments,
                                   List<DocumentView> documents) {
    }

    private final KycService kyc;

    public KycController(KycService kyc) {
        this.kyc = kyc;
    }

    @GetMapping("/api/v1/verifications/me")
    public ResponseEntity<VerificationView> mine() {
        IdentityVerification v = kyc.current(CurrentUser.id());
        return v == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(view(v));
    }

    @PostMapping("/api/v1/verifications")
    @ResponseStatus(HttpStatus.CREATED)
    public VerificationView start(@Valid @RequestBody StartRequest r) {
        return view(kyc.start(CurrentUser.id(), r.profileType()));
    }

    @PostMapping(value = "/api/v1/verifications/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public DocumentView upload(@PathVariable Long id, @RequestParam("type") DocumentType type,
                               @RequestParam("file") MultipartFile file) throws IOException {
        IdentityDocument d = kyc.upload(CurrentUser.id(), id, type, file.getOriginalFilename(), file.getBytes());
        return docView(d);
    }

    /** Retour au choix du profil : abandonne le dossier tant qu'il est en brouillon. */
    @DeleteMapping("/api/v1/verifications/{id}")
    public ResponseEntity<Void> abandon(@PathVariable Long id) {
        kyc.abandonDraft(CurrentUser.id(), id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/v1/verifications/{id}/submit")
    public VerificationView submit(@PathVariable Long id, @Valid @RequestBody(required = false) SubmitRequest r) {
        SubmitRequest req = r == null ? new SubmitRequest(null, null, null) : r;
        return view(kyc.submit(CurrentUser.id(), id, req.rccmNumber(), req.taxId(), req.beneficialOwnersInfo()));
    }

    @GetMapping("/api/v1/verifications/documents/{docId}")
    public ResponseEntity<byte[]> myDocument(@PathVariable Long docId) {
        var me = CurrentUser.get();
        return file(kyc.readDocument(me.id(), me.hasPermission("KYC_DOCUMENT_READ"), docId));
    }

    @GetMapping("/api/v1/users/{userCode}/photo")
    public ResponseEntity<byte[]> photo(@PathVariable String userCode) {
        return file(kyc.profilePhoto(CurrentUser.id(), userCode));
    }

    // ---------- Administration ----------

    @GetMapping("/api/v1/admin/verifications")
    @PreAuthorize("hasAuthority('KYC_REVIEW')")
    public PageResponse<VerificationView> pending(@RequestParam(defaultValue = "0") int page,
                                                  @RequestParam(defaultValue = "20") int size) {
        return PageResponse.of(kyc.pending(PageRequest.of(page, Math.min(size, 100))), this::view);
    }

    @GetMapping("/api/v1/admin/verifications/{id}")
    @PreAuthorize("hasAuthority('KYC_REVIEW')")
    public VerificationView detail(@PathVariable Long id) {
        return view(kyc.get(id));
    }

    @PostMapping("/api/v1/admin/verifications/{id}/decision")
    @PreAuthorize("hasAuthority('KYC_REVIEW')")
    public VerificationView decide(@PathVariable Long id, @Valid @RequestBody DecisionRequest r) {
        return view(kyc.decide(CurrentUser.id(), id, r.approve(), r.reason()));
    }

    private VerificationView view(IdentityVerification v) {
        return new VerificationView(v.getId(), v.getUserId(), v.getProfileType().name(), v.getStatus().name(),
                v.getRejectionReason(), v.getSubmittedAt(), v.getReviewedAt(),
                IdentityVerification.requiredDocuments(v.getProfileType()),
                kyc.documentsOf(v.getId()).stream().map(this::docView).toList());
    }

    private DocumentView docView(IdentityDocument d) {
        return new DocumentView(d.getId(), d.getDocumentType().name(), d.getContentType(), d.getSizeBytes(), d.getCreatedAt());
    }

    private static ResponseEntity<byte[]> file(FileContent f) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(f.contentType()))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header("X-Content-Type-Options", "nosniff")
                .body(f.data());
    }
}
