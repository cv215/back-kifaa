package com.kifaa.identityaccess.service;

import com.kifaa.document.FileValidator;
import com.kifaa.document.StorageService;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.web.AuthDtos.UserSummary;
import com.kifaa.shared.audit.AuditService;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Photo de profil choisie par l'utilisateur : elle permet à ses partenaires de transaction de l'identifier.
 * Le fichier est vérifié par signature (JPEG, PNG, WebP), chiffré, puis stocké dans le bucket privé.
 */
@Service
public class ProfilePhotoService {

    /** Le navigateur recadre et compresse la photo avant l'envoi ; 3 Mo laisse une marge confortable. */
    public static final long MAX_BYTES = 3L * 1024 * 1024;

    private static final Logger log = LoggerFactory.getLogger(ProfilePhotoService.class);

    private final UserProfileRepository profiles;
    private final UserRepository users;
    private final StorageService storage;
    private final UserSummaryAssembler assembler;
    private final AuditService audit;
    private final Clock clock;

    public ProfilePhotoService(UserProfileRepository profiles, UserRepository users, StorageService storage,
                               UserSummaryAssembler assembler, AuditService audit, Clock clock) {
        this.profiles = profiles;
        this.users = users;
        this.storage = storage;
        this.assembler = assembler;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public UserSummary upload(Long userId, byte[] data) {
        String contentType = FileValidator.detectImageType(data, MAX_BYTES);
        UserProfile p = profiles.findByUserId(userId).orElseThrow();
        String key = "avatars/" + userId + "/" + UUID.randomUUID();
        storage.putEncrypted(key, data);
        String previous = p.setAvatar(key, contentType, Instant.now(clock));
        deleteAfterCommit(previous);
        audit.log(userId, "PROFILE_PHOTO_UPDATED", "User", userId, "type=" + contentType);
        return assembler.toSummary(users.findById(userId).orElseThrow());
    }

    @Transactional
    public UserSummary remove(Long userId) {
        UserProfile p = profiles.findByUserId(userId).orElseThrow();
        String previous = p.clearAvatar(Instant.now(clock));
        if (previous != null) {
            deleteAfterCommit(previous);
            audit.log(userId, "PROFILE_PHOTO_REMOVED", "User", userId, null);
        }
        return assembler.toSummary(users.findById(userId).orElseThrow());
    }

    /** L'ancien fichier n'est effacé qu'une fois la base à jour : jamais de profil pointant vers un objet absent. */
    private void deleteAfterCommit(String key) {
        if (key == null) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    storage.delete(key);
                } catch (RuntimeException e) {
                    log.warn("Could not delete previous profile photo object: {}", e.getMessage());
                }
            }
        });
    }
}
