package com.kifaa.identityaccess.service;

import com.kifaa.identityaccess.domain.TrustedDevice;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.User.Mode;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.domain.UserSession;
import com.kifaa.identityaccess.repository.TrustedDeviceRepository;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.identityaccess.web.AuthDtos.UserSummary;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    public record RecipientView(String userCode, String displayName, boolean hasPhoto, String accountType) {
    }

    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final UserSessionRepository sessions;
    private final TrustedDeviceRepository devices;
    private final UserSummaryAssembler assembler;
    private final AuditService audit;
    private final Clock clock;

    public UserService(UserRepository users, UserProfileRepository profiles, UserSessionRepository sessions,
                       TrustedDeviceRepository devices, UserSummaryAssembler assembler, AuditService audit, Clock clock) {
        this.users = users;
        this.profiles = profiles;
        this.sessions = sessions;
        this.devices = devices;
        this.assembler = assembler;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public UserSummary me(Long userId) {
        return assembler.toSummary(users.findById(userId).orElseThrow());
    }

    /** Changement de mode client/fournisseur sans second compte ni déconnexion (CDC §4). */
    @Transactional
    public UserSummary switchMode(Long userId, Mode mode) {
        User u = users.findById(userId).orElseThrow();
        if (u.getAccountType() != User.AccountType.INDIVIDUAL) {
            throw BusinessException.badRequest("MODE_NOT_APPLICABLE", "Only individual accounts can switch mode");
        }
        u.switchMode(mode, Instant.now(clock));
        audit.log(userId, "MODE_SWITCHED", "User", userId, "mode=" + mode);
        return assembler.toSummary(u);
    }

    @Transactional
    public UserSummary updateProfile(Long userId, String city, String language) {
        UserProfile p = profiles.findByUserId(userId).orElseThrow();
        p.update(city, language, Instant.now(clock));
        return assembler.toSummary(users.findById(userId).orElseThrow());
    }

    @Transactional(readOnly = true)
    public List<UserSession> sessions(Long userId) {
        return sessions.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional(readOnly = true)
    public List<TrustedDevice> devices(Long userId) {
        return devices.findByUserIdOrderByLastSeenAtDesc(userId);
    }

    @Transactional
    public void revokeDevice(Long userId, Long deviceRowId) {
        TrustedDevice d = devices.findById(deviceRowId).filter(x -> x.getUserId().equals(userId))
                .orElseThrow(() -> BusinessException.notFound("DEVICE_NOT_FOUND", "Device not found"));
        d.revoke(Instant.now(clock));
        audit.log(userId, "DEVICE_REVOKED", "TrustedDevice", deviceRowId, null);
    }

    /**
     * Recherche d'un destinataire par son ID utilisateur public. Retourne uniquement les
     * informations minimales nécessaires à la vérification (prénom + initiale, photo).
     */
    @Transactional(readOnly = true)
    public RecipientView lookupRecipient(Long requesterId, String userCode) {
        User u = users.findByUserCode(userCode.trim().toUpperCase())
                .filter(x -> x.getStatus() == User.Status.ACTIVE && x.getAccountType() != User.AccountType.STAFF)
                .orElseThrow(() -> BusinessException.notFound("RECIPIENT_NOT_FOUND", "No active user with this ID"));
        if (u.getId().equals(requesterId)) {
            throw BusinessException.badRequest("RECIPIENT_IS_SELF", "You cannot select yourself");
        }
        UserProfile p = profiles.findByUserId(u.getId()).orElseThrow();
        return new RecipientView(u.getUserCode(), p.maskedName(), p.hasPhoto(),
                u.getAccountType().name());
    }
}
