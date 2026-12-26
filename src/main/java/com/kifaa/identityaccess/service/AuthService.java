package com.kifaa.identityaccess.service;

import com.kifaa.commission.referral.ReferralRelationship;
import com.kifaa.commission.referral.ReferralRelationshipRepository;
import com.kifaa.identityaccess.domain.OtpChallenge.Channel;
import com.kifaa.identityaccess.domain.OtpChallenge.Purpose;
import com.kifaa.identityaccess.domain.Role;
import com.kifaa.identityaccess.domain.TrustedDevice;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.User.AccountType;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.domain.UserSession;
import com.kifaa.identityaccess.repository.RoleRepository;
import com.kifaa.identityaccess.repository.TrustedDeviceRepository;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.identityaccess.security.JwtService;
import com.kifaa.identityaccess.web.AuthDtos.ChangePasswordRequest;
import com.kifaa.identityaccess.web.AuthDtos.DeviceVerifyRequest;
import com.kifaa.identityaccess.web.AuthDtos.ForgotPasswordResponse;
import com.kifaa.identityaccess.web.AuthDtos.LoginRequest;
import com.kifaa.identityaccess.web.AuthDtos.LoginResponse;
import com.kifaa.identityaccess.web.AuthDtos.RegisterRequest;
import com.kifaa.identityaccess.web.AuthDtos.ResetPasswordRequest;
import com.kifaa.identityaccess.web.AuthDtos.TokenResponse;
import com.kifaa.kyc.domain.BusinessProfile;
import com.kifaa.kyc.repository.BusinessProfileRepository;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final RoleRepository roles;
    private final UserSessionRepository sessions;
    private final TrustedDeviceRepository devices;
    private final BusinessProfileRepository businessProfiles;
    private final ReferralRelationshipRepository referrals;
    private final OtpService otp;
    private final JwtService jwt;
    private final PasswordEncoder encoder;
    private final UserSummaryAssembler assembler;
    private final AuditService audit;
    private final KifaaProperties props;
    private final Clock clock;

    public AuthService(UserRepository users, UserProfileRepository profiles, RoleRepository roles,
                       UserSessionRepository sessions, TrustedDeviceRepository devices,
                       BusinessProfileRepository businessProfiles, ReferralRelationshipRepository referrals,
                       OtpService otp, JwtService jwt, PasswordEncoder encoder, UserSummaryAssembler assembler,
                       AuditService audit, KifaaProperties props, Clock clock) {
        this.users = users;
        this.profiles = profiles;
        this.roles = roles;
        this.sessions = sessions;
        this.devices = devices;
        this.businessProfiles = businessProfiles;
        this.referrals = referrals;
        this.otp = otp;
        this.jwt = jwt;
        this.encoder = encoder;
        this.assembler = assembler;
        this.audit = audit;
        this.props = props;
        this.clock = clock;
        this.dummyHash = encoder.encode(Hashing.randomToken(16));
    }

    private final String dummyHash;

    @Transactional
    public TokenResponse register(RegisterRequest r, String ip, String userAgent) {
        if (r.accountType() == AccountType.STAFF) {
            throw BusinessException.badRequest("INVALID_ACCOUNT_TYPE", "Staff accounts are created by administrators");
        }
        if (!Boolean.TRUE.equals(r.acceptTerms())) {
            throw BusinessException.badRequest("TERMS_NOT_ACCEPTED", "Terms of use and privacy policy must be accepted");
        }
        if (r.accountType() == AccountType.BUSINESS && (r.companyName() == null || r.companyName().isBlank())) {
            throw BusinessException.badRequest("COMPANY_NAME_REQUIRED", "Company name is required for a business account");
        }
        String email = r.email().trim().toLowerCase(Locale.ROOT);
        String phone = normalizePhone(r.phone());
        if (users.existsByEmailIgnoreCase(email)) {
            throw BusinessException.conflict("EMAIL_ALREADY_USED", "Email already used");
        }
        if (users.existsByPhone(phone)) {
            throw BusinessException.conflict("PHONE_ALREADY_USED", "Phone already used");
        }
        Instant now = Instant.now(clock);
        User referrer = null;
        if (r.referralCode() != null && !r.referralCode().isBlank()) {
            referrer = users.findByReferralCode(r.referralCode().trim().toUpperCase(Locale.ROOT))
                    .orElseThrow(() -> BusinessException.badRequest("REFERRAL_CODE_UNKNOWN", "Unknown referral code"));
        }
        User u = new User(newUserCode(), newReferralCode(), email, phone, encoder.encode(r.password()),
                r.accountType(), now);
        u.getRoles().add(roles.findByCode(r.accountType() == AccountType.BUSINESS ? Role.BUSINESS : Role.USER)
                .orElseThrow());
        if (referrer != null) {
            u.setReferredByUserId(referrer.getId());
        }
        u.acceptTerms(com.kifaa.legal.LegalProperties.TERMS_VERSION, now);   // preuve du consentement (loi 2010/021, art. 26)
        users.save(u);
        profiles.save(new UserProfile(u.getId(), r.firstName().trim(), r.lastName().trim(), r.country(),
                r.city() == null ? "" : r.city().trim(), r.preferredLanguage() == null ? "fr" : r.preferredLanguage(), now));
        if (r.accountType() == AccountType.BUSINESS) {
            businessProfiles.save(new BusinessProfile(u.getId(), r.companyName().trim(), now));
        }
        if (referrer != null) {
            referrals.save(new ReferralRelationship(referrer.getId(), u.getId(), now));
        }
        devices.save(new TrustedDevice(u.getId(), r.deviceId(), r.deviceLabel(), now));
        otp.issue(u, Purpose.EMAIL_VERIFICATION, Channel.EMAIL, null);
        // Pas de vérification du numéro de téléphone (décision du 10/12/2026) : seul l'e-mail est vérifié.
        audit.log(u.getId(), "USER_REGISTERED", "User", u.getId(), "type=" + r.accountType());
        return openSession(u, r.deviceId(), ip, userAgent, now);
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public LoginResponse login(LoginRequest r, String ip, String userAgent) {
        Instant now = Instant.now(clock);
        User u = findByIdentifier(r.identifier());
        if (u == null) {
            encoder.matches(r.password(), dummyHash); // temps de réponse homogène (anti-énumération)
            throw invalidCredentials();
        }
        // Compte bloqué ou verrouillé : le mot de passe n'est même pas vérifié (aucune tentative ne compte).
        if (u.isLoginBlocked()) {
            throw loginBlocked();
        }
        if (u.isLocked(now)) {
            throw accountLocked(u, now);
        }
        if (!encoder.matches(r.password(), u.getPasswordHash())) {
            User.LoginLock lock = u.registerFailedLogin(props.security().loginMaxAttempts(),
                    props.security().loginLockStepsMinutes(), !isSuperAdmin(u), now);
            audit.logIndependent(u.getId(), "LOGIN_FAILED", "User", u.getId(), null);
            if (lock == User.LoginLock.TEMPORARY) {
                audit.logIndependent(u.getId(), "ACCOUNT_LOCKED", "User", u.getId(),
                        "lockout=" + u.getLoginLockouts() + " until=" + u.getLockedUntil());
                throw accountLocked(u, now);
            }
            if (lock == User.LoginLock.BLOCKED) {
                int revoked = sessions.revokeAll(u.getId(), now); // plus aucun accès jusqu'au service client
                audit.logIndependent(u.getId(), "ACCOUNT_LOGIN_BLOCKED", "User", u.getId(), "revokedSessions=" + revoked);
                throw loginBlocked();
            }
            throw invalidCredentials();
        }
        // Suppression demandée (délai de grâce) : le mot de passe est correct, on propose de récupérer le compte.
        if (u.getStatus() == User.Status.PENDING_DELETION && deletion != null) {
            if (!Boolean.TRUE.equals(r.restoreAccount())) {
                throw new BusinessException("ACCOUNT_DELETION_PENDING", HttpStatus.CONFLICT, "Account deletion is pending")
                        .withDetail("scheduledAt", String.valueOf(u.getDeletionScheduledAt()));
            }
            deletion.restore(u);
        }
        if (u.getStatus() != User.Status.ACTIVE) {
            throw BusinessException.forbidden("ACCOUNT_SUSPENDED", "Account is not active");
        }
        u.registerSuccessfulLogin(now);

        var device = devices.findByUserIdAndDeviceId(u.getId(), r.deviceId());
        boolean hasAnyDevice = !devices.findByUserIdOrderByLastSeenAtDesc(u.getId()).isEmpty();
        if (device.map(TrustedDevice::isTrusted).orElse(false)) {
            device.get().seen(now);
        } else if (!hasAnyDevice) {
            devices.save(new TrustedDevice(u.getId(), r.deviceId(), r.deviceLabel(), now)); // tout premier appareil
        } else {
            // Numéro non vérifié : le code part toujours sur l'adresse e-mail (vérifiée), jamais par SMS.
            Channel sent = otp.issue(u, Purpose.NEW_DEVICE, Channel.EMAIL, r.deviceId()).getChannel();
            audit.log(u.getId(), "NEW_DEVICE_CHALLENGE", "User", u.getId(), "channel=" + sent);
            return new LoginResponse(true, sent.name(), null);
        }
        audit.log(u.getId(), "LOGIN_SUCCESS", "User", u.getId(), null);
        return new LoginResponse(false, null, openSession(u, r.deviceId(), ip, userAgent, now));
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public TokenResponse verifyDevice(DeviceVerifyRequest r, String ip, String userAgent) {
        User u = findByIdentifier(r.identifier());
        // Verrou temporaire (trop d'échecs) : aucune session ne s'ouvre, même avec un code valide.
        if (u == null || u.getStatus() != User.Status.ACTIVE || u.isLoginBlocked() || u.isLocked(Instant.now(clock))) {
            throw BusinessException.badRequest("OTP_INVALID", "Invalid or expired code");
        }
        otp.verify(u, Purpose.NEW_DEVICE, r.code(), r.deviceId());
        Instant now = Instant.now(clock);
        devices.findByUserIdAndDeviceId(u.getId(), r.deviceId()).ifPresentOrElse(d -> d.restore(now),
                () -> devices.save(new TrustedDevice(u.getId(), r.deviceId(), r.deviceLabel(), now)));
        audit.log(u.getId(), "DEVICE_TRUSTED", "User", u.getId(), null);
        return openSession(u, r.deviceId(), ip, userAgent, now);
    }

    @Transactional
    public TokenResponse refresh(String refreshToken) {
        Instant now = Instant.now(clock);
        UserSession s = sessions.findByRefreshTokenHash(Hashing.sha256Hex(refreshToken))
                .orElseThrow(() -> new BusinessException("INVALID_REFRESH_TOKEN", HttpStatus.UNAUTHORIZED, "Invalid session"));
        User u = users.findById(s.getUserId()).orElseThrow();
        if (!s.isActive(now) || u.getStatus() != User.Status.ACTIVE || u.isLoginBlocked()) {
            throw new BusinessException("INVALID_REFRESH_TOKEN", HttpStatus.UNAUTHORIZED, "Invalid session");
        }
        String newRefresh = Hashing.randomToken(32);
        s.rotate(Hashing.sha256Hex(newRefresh), now, now.plusSeconds(props.security().refreshTokenDays() * 86400L));
        return tokens(u, s, newRefresh);
    }

    @Transactional
    public void logout(Long sessionId) {
        sessions.findById(sessionId).ifPresent(s -> s.revoke(Instant.now(clock)));
    }

    @Transactional
    public int logoutAll(Long userId) {
        int n = sessions.revokeAll(userId, Instant.now(clock));
        audit.log(userId, "LOGOUT_ALL", "User", userId, "sessions=" + n);
        return n;
    }

    @Transactional
    public TokenResponse changePassword(Long userId, Long sessionId, ChangePasswordRequest r) {
        User u = users.findById(userId).orElseThrow();
        if (!encoder.matches(r.currentPassword(), u.getPasswordHash())) {
            throw BusinessException.badRequest("INVALID_CURRENT_PASSWORD", "Current password is incorrect");
        }
        if (encoder.matches(r.newPassword(), u.getPasswordHash())) {
            throw BusinessException.badRequest("PASSWORD_REUSED", "New password must differ from the current one");
        }
        Instant now = Instant.now(clock);
        u.changePassword(encoder.encode(r.newPassword()), now);
        // les autres sessions sont révoquées ; la session courante reçoit de nouveaux jetons
        sessions.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .filter(s -> !s.getId().equals(sessionId)).forEach(s -> s.revoke(now));
        UserSession current = sessions.findById(sessionId).orElseThrow();
        String newRefresh = Hashing.randomToken(32);
        current.rotate(Hashing.sha256Hex(newRefresh), now, now.plusSeconds(props.security().refreshTokenDays() * 86400L));
        audit.log(userId, "PASSWORD_CHANGED", "User", userId, null);
        return tokens(u, current, newRefresh);
    }

    /**
     * Mot de passe oublié : envoie un code à 6 chiffres sur l'adresse e-mail du compte, que l'identifiant saisi soit
     * l'e-mail ou le numéro (le numéro n'étant pas vérifié, aucun code de sécurité ne part par SMS).
     * La réponse est identique que le compte existe ou non, et le dépassement du quota d'envoi n'est pas révélé.
     * Volontairement non transactionnel : OtpService.issue a sa propre transaction (un refus ne doit rien annuler d'autre).
     */
    public ForgotPasswordResponse requestPasswordReset(String identifier) {
        // La réponse ne dépend pas de l'existence du compte.
        Channel ch = Channel.EMAIL;
        User u = findByIdentifier(identifier);
        if (u == null || !resettable(u) || u.isLoginBlocked()) {
            return new ForgotPasswordResponse(ch.name());
        }
        try {
            otp.issue(u, Purpose.PASSWORD_RESET, ch, null);
            audit.logIndependent(u.getId(), "PASSWORD_RESET_REQUESTED", "User", u.getId(), "channel=" + ch);
        } catch (BusinessException e) {
            audit.logIndependent(u.getId(), "PASSWORD_RESET_THROTTLED", "User", u.getId(), e.getMessage());
        }
        return new ForgotPasswordResponse(ch.name());
    }

    /** Réinitialisation par code : nouveau mot de passe, verrouillage levé, toutes les sessions révoquées. */
    @Transactional(noRollbackFor = BusinessException.class)
    public void resetPassword(ResetPasswordRequest r) {
        User u = findByIdentifier(r.identifier());
        if (u == null || !resettable(u) || u.isLoginBlocked()) {
            throw BusinessException.badRequest("OTP_INVALID", "Invalid or expired code");
        }
        otp.verify(u, Purpose.PASSWORD_RESET, r.code(), null);
        Instant now = Instant.now(clock);
        u.changePassword(encoder.encode(r.newPassword()), now);
        u.clearLoginLock(now);
        int revoked = sessions.revokeAll(u.getId(), now);
        audit.log(u.getId(), "PASSWORD_RESET", "User", u.getId(), "revokedSessions=" + revoked);
    }

    @Transactional
    public void sendVerificationOtp(Long userId, String target) {
        User u = users.findById(userId).orElseThrow();
        if (!"EMAIL".equals(target)) {
            throw BusinessException.badRequest("PHONE_VERIFICATION_DISABLED", "Only the e-mail address is verified");
        }
        if (u.isEmailVerified()) {
            throw BusinessException.badRequest("ALREADY_VERIFIED", "Already verified");
        }
        otp.issue(u, Purpose.EMAIL_VERIFICATION, Channel.EMAIL, null);
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public void verifyContact(Long userId, String target, String code) {
        User u = users.findById(userId).orElseThrow();
        Instant now = Instant.now(clock);
        if (!"EMAIL".equals(target)) {
            throw BusinessException.badRequest("PHONE_VERIFICATION_DISABLED", "Only the e-mail address is verified");
        }
        otp.verify(u, Purpose.EMAIL_VERIFICATION, code, null);
        u.setEmailVerified(true);
        u.touch(now);
        audit.log(userId, target + "_VERIFIED", "User", userId, null);
    }

    private TokenResponse openSession(User u, String deviceId, String ip, String userAgent, Instant now) {
        String refresh = Hashing.randomToken(32);
        UserSession s = sessions.save(new UserSession(u.getId(), Hashing.sha256Hex(refresh), deviceId, ip, userAgent,
                now, now.plusSeconds(props.security().refreshTokenDays() * 86400L)));
        return tokens(u, s, refresh);
    }

    private TokenResponse tokens(User u, UserSession s, String refresh) {
        String access = jwt.issueAccessToken(u.getId(), u.getUserCode(), s.getId(),
                UserSummaryAssembler.permissionCodes(u), UserSummaryAssembler.roleCodes(u), u.isMustChangePassword());
        return new TokenResponse(access, refresh, jwt.accessTokenSeconds(), u.isMustChangePassword(),
                assembler.toSummary(u));
    }

    private User findByIdentifier(String identifier) {
        String id = identifier.trim();
        if (id.contains("@")) {
            return users.findByEmailIgnoreCase(id).orElse(null);
        }
        return users.findByPhone(normalizePhone(id)).orElse(null);
    }

    public static String normalizePhone(String phone) {
        String p = phone.replaceAll("[\\s.-]", "");
        return p.startsWith("+") ? p : "+" + p;
    }

    /** Blocage temporaire : le client affiche la durée restante (arrondie à la minute supérieure). */
    /** Mot de passe oublié : possible aussi pendant le délai de grâce d'une suppression (pour pouvoir récupérer le compte). */
    private static boolean resettable(User u) {
        return u.getStatus() == User.Status.ACTIVE || u.getStatus() == User.Status.PENDING_DELETION;
    }

    private AccountDeletionService deletion;

    /** Injection par mutateur : le constructeur (et les tests qui l'utilisent) reste inchangé. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDeletion(AccountDeletionService deletion) {
        this.deletion = deletion;
    }

    private static BusinessException accountLocked(User u, Instant now) {
        long minutes = Math.max(1, (java.time.Duration.between(now, u.getLockedUntil()).getSeconds() + 59) / 60);
        return new BusinessException("ACCOUNT_LOCKED", HttpStatus.LOCKED, "Account temporarily locked")
                .withDetail("minutes", Long.toString(minutes));
    }

    private static BusinessException loginBlocked() {
        return BusinessException.forbidden("ACCOUNT_LOGIN_BLOCKED", "Account blocked after repeated failed sign-ins: contact support");
    }

    /** Le super administrateur n'est jamais bloqué définitivement (sinon plus personne ne pourrait débloquer). */
    private static boolean isSuperAdmin(User u) {
        return u.getRoles().stream().anyMatch(r -> Role.SUPER_ADMIN.equals(r.getCode()));
    }

    private static BusinessException invalidCredentials() {
        return new BusinessException("INVALID_CREDENTIALS", HttpStatus.UNAUTHORIZED, "Invalid credentials");
    }

    /** ID utilisateur public : « KF » + 8 caractères. Distinct du code de parrainage et des ID de transaction. */
    public String newUserCode() {
        String c;
        do {
            c = "KF" + Hashing.alnumCode(8);
        } while (users.existsByUserCode(c));
        return c;
    }

    public String newReferralCode() {
        String c;
        do {
            c = "P" + Hashing.alnumCode(7);
        } while (users.existsByReferralCode(c));
        return c;
    }
}
