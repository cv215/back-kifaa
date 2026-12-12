package com.kifaa.kyc.service;

import com.kifaa.document.FileValidator;
import com.kifaa.document.StorageService;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.service.KycStatusPort;
import com.kifaa.kyc.domain.IdentityDocument;
import com.kifaa.kyc.domain.IdentityVerification;
import com.kifaa.kyc.domain.IdentityVerification.DocumentType;
import com.kifaa.kyc.domain.IdentityVerification.ProfileType;
import com.kifaa.kyc.domain.IdentityVerification.Status;
import com.kifaa.kyc.repository.BusinessProfileRepository;
import com.kifaa.kyc.repository.IdentityDocumentRepository;
import com.kifaa.kyc.repository.IdentityVerificationRepository;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class KycService implements KycStatusPort {

    public record FileContent(String filename, String contentType, byte[] data) {
    }

    private final IdentityVerificationRepository verifications;
    private final IdentityDocumentRepository documents;
    private final BusinessProfileRepository businessProfiles;
    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final StorageService storage;
    private final AuditService audit;
    private final KifaaProperties props;
    private final Clock clock;
    private final com.kifaa.notification.UserNotifier notifier;

    public KycService(IdentityVerificationRepository verifications, IdentityDocumentRepository documents,
                      BusinessProfileRepository businessProfiles, UserRepository users, UserProfileRepository profiles,
                      StorageService storage, AuditService audit, KifaaProperties props, Clock clock,
                      com.kifaa.notification.UserNotifier notifier) {
        this.notifier = notifier;
        this.verifications = verifications;
        this.documents = documents;
        this.businessProfiles = businessProfiles;
        this.users = users;
        this.profiles = profiles;
        this.storage = storage;
        this.audit = audit;
        this.props = props;
        this.clock = clock;
    }

    // ---------- KycStatusPort ----------

    @Override
    @Transactional(readOnly = true)
    public String latestStatus(Long userId) {
        return verifications.findFirstByUserIdOrderByCreatedAtDesc(userId).map(v -> v.getStatus().name()).orElse("NONE");
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isVerified(Long userId) {
        return verifications.existsByUserIdAndStatus(userId, Status.VERIFIED);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isVerifiedAsSupplier(Long userId) {
        return verifications.existsByUserIdAndStatusAndProfileTypeIn(userId, Status.VERIFIED,
                List.of(ProfileType.SUPPLIER, ProfileType.BUSINESS));
    }

    @Override
    @Transactional(readOnly = true)
    public String companyName(Long userId) {
        return businessProfiles.findByUserId(userId).map(b -> b.getCompanyName()).orElse(null);
    }

    // ---------- Parcours utilisateur ----------

    @Transactional(readOnly = true)
    public IdentityVerification current(Long userId) {
        return verifications.findFirstByUserIdOrderByCreatedAtDesc(userId).orElse(null);
    }

    @Transactional(readOnly = true)
    public List<IdentityDocument> documentsOf(Long verificationId) {
        return documents.findByVerificationIdOrderByCreatedAtAsc(verificationId);
    }

    @Transactional
    public IdentityVerification start(Long userId, ProfileType type) {
        User u = users.findById(userId).orElseThrow();
        if (u.getAccountType() == User.AccountType.STAFF) {
            throw BusinessException.badRequest("KYC_NOT_APPLICABLE", "Staff accounts do not need KYC");
        }
        boolean business = u.getAccountType() == User.AccountType.BUSINESS;
        if (business != (type == ProfileType.BUSINESS)) {
            throw BusinessException.badRequest("KYC_PROFILE_MISMATCH", "Profile type does not match the account type");
        }
        IdentityVerification latest = current(userId);
        if (latest != null) {
            if (latest.getStatus() == Status.DRAFT && latest.getProfileType() == type) {
                return latest;
            }
            if (latest.getStatus() == Status.PENDING) {
                throw BusinessException.conflict("KYC_ALREADY_PENDING", "A file is already under review");
            }
            if (latest.getStatus() == Status.VERIFIED && (latest.getProfileType() == type
                    || latest.getProfileType() == ProfileType.SUPPLIER)) {
                throw BusinessException.conflict("KYC_ALREADY_VERIFIED", "Already verified for this profile");
            }
        }
        IdentityVerification v = verifications.save(new IdentityVerification(userId, type, Instant.now(clock)));
        audit.log(userId, "KYC_STARTED", "IdentityVerification", v.getId(), "type=" + type);
        return v;
    }

    /**
     * Abandon d'un dossier encore en brouillon (l'utilisateur s'est trompé de profil) : le dossier et ses pièces
     * sont supprimés et l'on revient à l'état précédent (aucun dossier, ou le dossier antérieur). Un dossier déjà
     * soumis, vérifié ou rejeté ne peut pas être supprimé.
     */
    @Transactional
    public void abandonDraft(Long userId, Long verificationId) {
        IdentityVerification v = owned(userId, verificationId);
        if (v.getStatus() != Status.DRAFT) {
            throw BusinessException.conflict("KYC_NOT_EDITABLE", "Only a draft can be abandoned");
        }
        List<IdentityDocument> docs = documents.findByVerificationIdOrderByCreatedAtAsc(verificationId);
        Set<Long> ids = docs.stream().map(IdentityDocument::getId).collect(Collectors.toSet());
        Instant now = Instant.now(clock);
        // La photo du visage de ce brouillon ne sert plus de photo de profil.
        profiles.findByUserId(userId).filter(p -> p.getPhotoDocumentId() != null && ids.contains(p.getPhotoDocumentId()))
                .ifPresent(p -> p.setPhotoDocumentId(null, now));
        List<String> keys = docs.stream().map(IdentityDocument::getStorageKey).toList();
        documents.deleteAll(docs);
        verifications.delete(v);
        audit.log(userId, "KYC_DRAFT_ABANDONED", "IdentityVerification", verificationId,
                "type=" + v.getProfileType() + " documents=" + docs.size());
        // Les fichiers ne sont effacés qu'une fois la base à jour : jamais de ligne pointant vers un objet absent.
        if (!keys.isEmpty() && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    for (String k : keys) {
                        try {
                            storage.delete(k);
                        } catch (RuntimeException e) {
                            org.slf4j.LoggerFactory.getLogger(KycService.class).warn("Could not delete abandoned KYC object: {}", e.getMessage());
                        }
                    }
                }
            });
        }
    }

    @Transactional
    public IdentityDocument upload(Long userId, Long verificationId, DocumentType type, String filename, byte[] data) {
        IdentityVerification v = owned(userId, verificationId);
        if (v.getStatus() != Status.DRAFT) {
            throw BusinessException.conflict("KYC_NOT_EDITABLE", "Documents can only be added to a draft");
        }
        if (!IdentityVerification.allowedDocuments(v.getProfileType()).contains(type)) {
            throw BusinessException.badRequest("DOCUMENT_TYPE_NOT_ALLOWED", "Document type not expected for this profile");
        }
        String contentType = FileValidator.detectAllowedType(data, props.storage().maxUploadBytes());
        if ((type == DocumentType.FACE_PHOTO || type == DocumentType.SELFIE_WITH_ID || type == DocumentType.PREMISES_PHOTO)
                && contentType.equals("application/pdf")) {
            throw BusinessException.badRequest("PHOTO_REQUIRED", "A photo (JPEG or PNG) is required");
        }
        String key = "kyc/" + userId + "/" + verificationId + "/" + UUID.randomUUID();
        storage.putEncrypted(key, data);
        Instant now = Instant.now(clock);
        IdentityDocument doc = documents.save(new IdentityDocument(verificationId, userId, type, key,
                FileValidator.safeFilename(filename), contentType, data.length, Hashing.sha256Hex(data), now));
        if (type == DocumentType.FACE_PHOTO) {
            profiles.findByUserId(userId).ifPresent(p -> p.setPhotoDocumentId(doc.getId(), now));
        }
        audit.log(userId, "KYC_DOCUMENT_UPLOADED", "IdentityDocument", doc.getId(), "type=" + type);
        return doc;
    }

    @Transactional
    public IdentityVerification submit(Long userId, Long verificationId, String rccmNumber, String taxId,
                                       String beneficialOwnersInfo) {
        IdentityVerification v = owned(userId, verificationId);
        Set<DocumentType> present = documents.findByVerificationIdOrderByCreatedAtAsc(verificationId).stream()
                .map(IdentityDocument::getDocumentType).collect(Collectors.toCollection(() -> EnumSet.noneOf(DocumentType.class)));
        Set<DocumentType> missing = EnumSet.copyOf(IdentityVerification.requiredDocuments(v.getProfileType()));
        missing.removeAll(present);
        if (!missing.isEmpty()) {
            throw BusinessException.unprocessable("KYC_DOCUMENTS_MISSING", "Missing documents: " + missing);
        }
        Instant now = Instant.now(clock);
        if (v.getProfileType() == ProfileType.BUSINESS) {
            if (rccmNumber == null || rccmNumber.isBlank() || taxId == null || taxId.isBlank()) {
                throw BusinessException.badRequest("BUSINESS_INFO_REQUIRED", "RCCM number and tax ID are required");
            }
            businessProfiles.findByUserId(userId).orElseThrow()
                    .updateLegalInfo(rccmNumber.trim(), taxId.trim(), beneficialOwnersInfo, now);
        }
        try {
            v.submit(now);
        } catch (IllegalStateException e) {
            throw BusinessException.conflict("KYC_NOT_EDITABLE", e.getMessage());
        }
        audit.log(userId, "KYC_SUBMITTED", "IdentityVerification", v.getId(), null);
        return v;
    }

    // ---------- Revue (agent de vérification) ----------

    @Transactional(readOnly = true)
    public Page<IdentityVerification> pending(Pageable pageable) {
        return verifications.findByStatusOrderBySubmittedAtAsc(Status.PENDING, pageable);
    }

    @Transactional(readOnly = true)
    public IdentityVerification get(Long id) {
        return verifications.findById(id).orElseThrow(() -> BusinessException.notFound("KYC_NOT_FOUND", "Not found"));
    }

    @Transactional
    public IdentityVerification decide(Long reviewerId, Long verificationId, boolean approve, String reason) {
        IdentityVerification v = get(verificationId);
        if (v.getUserId().equals(reviewerId)) {
            throw BusinessException.forbidden("SEPARATION_OF_DUTIES", "You cannot review your own file");
        }
        Instant now = Instant.now(clock);
        try {
            if (approve) {
                v.approve(reviewerId, now);
            } else {
                if (reason == null || reason.isBlank()) {
                    throw BusinessException.badRequest("REJECTION_REASON_REQUIRED", "A reason is required");
                }
                v.reject(reviewerId, reason.trim(), now);
            }
        } catch (IllegalStateException e) {
            throw BusinessException.conflict("KYC_NOT_PENDING", e.getMessage());
        }
        audit.log(reviewerId, approve ? "KYC_APPROVED" : "KYC_REJECTED", "IdentityVerification", v.getId(), reason);
        notifyDecision(v.getUserId(), v.getProfileType(), approve, reason);
        return v;
    }

    /** Avis à l'utilisateur (e-mail + notification push), envoyé seulement une fois la décision enregistrée. */
    private void notifyDecision(Long userId, IdentityVerification.ProfileType type, boolean approved, String reason) {
        String what = switch (type) {
            case BUSINESS -> "Les documents de votre entreprise";
            case SUPPLIER -> "Vos documents de fournisseur";
            case CLIENT -> "Vos documents";
        };
        String whatEn = switch (type) {
            case BUSINESS -> "Your business documents";
            case SUPPLIER -> "Your supplier documents";
            case CLIENT -> "Your documents";
        };
        String subject = approved ? "Documents validés / Documents approved" : "Documents refusés / Documents rejected";
        String body = approved
                ? what + " ont été vérifiés et validés par notre équipe."
                        + (type == IdentityVerification.ProfileType.BUSINESS ? " Vos clients voient désormais le badge « Entreprise vérifiée »." : "")
                        + "\n\n" + whatEn + " have been verified and approved by our team."
                        + (type == IdentityVerification.ProfileType.BUSINESS ? " Your clients now see the “Verified business” badge." : "")
                : what + " n'ont pas été validés. Motif : " + reason.trim()
                        + "\nVous pouvez soumettre un nouveau dossier depuis la page Vérification."
                        + "\n\n" + whatEn + " were not approved. Reason: " + reason.trim()
                        + "\nYou can submit a new file from the Verification page.";
        Runnable send = () -> notifier.notifyAt("/app/verification", userId, subject, body);
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            send.run();
                        }
                    });
        } else {
            send.run();
        }
    }

    /** Lecture d'une pièce : propriétaire ou agent habilité. Chaque accès est journalisé. */
    @Transactional
    public FileContent readDocument(Long requesterId, boolean canReadAll, Long documentId) {
        IdentityDocument d = documents.findById(documentId)
                .orElseThrow(() -> BusinessException.notFound("DOCUMENT_NOT_FOUND", "Not found"));
        if (!canReadAll && !d.getUserId().equals(requesterId)) {
            throw BusinessException.notFound("DOCUMENT_NOT_FOUND", "Not found");
        }
        if (d.getPurgedAt() != null) {
            throw new BusinessException("DOCUMENT_PURGED", org.springframework.http.HttpStatus.GONE,
                    "Document destroyed at the end of its retention period");
        }
        audit.log(requesterId, "KYC_DOCUMENT_READ", "IdentityDocument", documentId, null);
        return new FileContent(d.getOriginalFilename(), d.getContentType(), storage.getDecrypted(d.getStorageKey()));
    }

    /** Photo de profil visible par un utilisateur authentifié pour identifier un destinataire (CDC §10, §12). */
    @Transactional
    public FileContent profilePhoto(Long requesterId, String userCode) {
        User u = users.findByUserCode(userCode).orElseThrow(() -> BusinessException.notFound("PHOTO_NOT_FOUND", "Not found"));
        var profile = profiles.findByUserId(u.getId()).orElse(null);
        if (profile != null && profile.getAvatarKey() != null) {
            if (!u.getId().equals(requesterId)) {
                audit.log(requesterId, "PROFILE_PHOTO_VIEWED", "User", u.getId(), null);
            }
            return new FileContent("photo", profile.getAvatarContentType(), storage.getDecrypted(profile.getAvatarKey()));
        }
        Long docId = profile == null ? null : profile.getPhotoDocumentId();
        if (docId == null) {
            throw BusinessException.notFound("PHOTO_NOT_FOUND", "Not found");
        }
        IdentityDocument d = documents.findById(docId).orElseThrow();
        // Photo du dossier KYC : montrée aux autres uniquement une fois le dossier vérifié
        // (un dossier en attente ou rejeté peut contenir une photo non contrôlée ou celle d'un tiers).
        boolean verified = verifications.findById(d.getVerificationId()).map(v -> v.getStatus() == Status.VERIFIED).orElse(false);
        if (!verified && !u.getId().equals(requesterId)) {
            throw BusinessException.notFound("PHOTO_NOT_FOUND", "Not found");
        }
        if (!u.getId().equals(requesterId)) {
            audit.log(requesterId, "PROFILE_PHOTO_VIEWED", "User", u.getId(), null);
        }
        return new FileContent("photo", d.getContentType(), storage.getDecrypted(d.getStorageKey()));
    }

    public long countPending() {
        return verifications.countByStatus(Status.PENDING);
    }

    private IdentityVerification owned(Long userId, Long verificationId) {
        return verifications.findById(verificationId).filter(v -> v.getUserId().equals(userId))
                .orElseThrow(() -> BusinessException.notFound("KYC_NOT_FOUND", "Not found"));
    }
}
