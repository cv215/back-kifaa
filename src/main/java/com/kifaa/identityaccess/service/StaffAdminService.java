package com.kifaa.identityaccess.service;

import com.kifaa.identityaccess.domain.Role;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.User.AccountType;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.RoleRepository;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.notification.NotificationSender;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Administration des comptes : personnel, suspension, rôles. */
@Service
public class StaffAdminService {

    /** Le mot de passe provisoire n'est jamais renvoyé à l'écran : il part uniquement dans la boîte e-mail du nouveau membre. */
    public record CreatedStaff(Long id, String email, String sentTo) {
    }

    private static final Set<String> STAFF_ROLES = Set.of("ADMIN", "VERIFICATION_AGENT", "FINANCE_AGENT",
            "DISPUTE_AGENT", "SUPPORT", "AUDITOR", "CHAT_AGENT", "ACTIVITY_VIEWER", "MARKETING");

    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final RoleRepository roles;
    private final UserSessionRepository sessions;
    private final AuthService authService;
    private final PasswordEncoder encoder;
    private final AuditService audit;
    private final Clock clock;
    private final NotificationSender sender;
    private final String loginUrl;

    public StaffAdminService(UserRepository users, UserProfileRepository profiles, RoleRepository roles,
                             UserSessionRepository sessions, AuthService authService, PasswordEncoder encoder,
                             AuditService audit, Clock clock, NotificationSender sender, KifaaProperties props) {
        this.sender = sender;
        List<String> origins = props.security().corsAllowedOrigins();
        this.loginUrl = (origins == null || origins.isEmpty() ? "" : origins.get(0).replaceAll("/+$", "")) + "/login";
        this.users = users;
        this.profiles = profiles;
        this.roles = roles;
        this.sessions = sessions;
        this.authService = authService;
        this.encoder = encoder;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Page<User> search(String q, Pageable pageable) {
        if (q == null || q.isBlank()) {
            return users.findAll(pageable);
        }
        String escaped = q.trim().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return users.search("%" + escaped + "%", pageable);
    }

    @Transactional(readOnly = true)
    public List<Role> roles() {
        return roles.findAll();
    }

    /**
     * Création d'un compte du personnel. Le rôle SUPER_ADMIN ne peut pas être attribué par l'API.
     * Un mot de passe temporaire aléatoire est retourné une seule fois ; il doit être changé à la première connexion.
     */
    @Transactional
    public CreatedStaff createStaff(Long actorId, String email, String phone, String firstName, String lastName,
                                    Set<String> roleCodes) {
        if (roleCodes.isEmpty() || !STAFF_ROLES.containsAll(roleCodes)) {
            throw BusinessException.badRequest("INVALID_ROLES", "Allowed roles: " + STAFF_ROLES);
        }
        String normEmail = email.trim().toLowerCase(Locale.ROOT);
        String normPhone = AuthService.normalizePhone(phone);
        if (users.existsByEmailIgnoreCase(normEmail) || users.existsByPhone(normPhone)) {
            throw BusinessException.conflict("ACCOUNT_ALREADY_EXISTS", "Email or phone already used");
        }
        Instant now = Instant.now(clock);
        String temporary = temporaryPassword();
        User u = new User(authService.newUserCode(), authService.newReferralCode(), normEmail, normPhone,
                encoder.encode(temporary), AccountType.STAFF, now);
        u.setMustChangePassword(true);
        u.setEmailVerified(true);
        for (String code : roleCodes) {
            u.getRoles().add(roles.findByCode(code).orElseThrow());
        }
        users.save(u);
        profiles.save(new UserProfile(u.getId(), firstName, lastName, "CM", "-", "fr", now));
        audit.log(actorId, "STAFF_CREATED", "User", u.getId(), "roles=" + roleCodes);
        // Envoi dans la transaction : si l'e-mail ne part pas, le compte n'est pas créé (aucun compte sans accès).
        sendCredentials(normEmail, firstName, temporary, roleCodes, false);
        return new CreatedStaff(u.getId(), normEmail, AccountDeletionService.maskEmail(normEmail));
    }

    /**
     * Nouveau mot de passe provisoire pour un membre du personnel (e-mail perdu, oubli) : envoyé par e-mail,
     * à changer à la connexion suivante ; ses sessions en cours sont fermées.
     */
    @Transactional
    public CreatedStaff resetStaffPassword(Long actorId, Long userId) {
        User u = users.findById(userId).orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "User not found"));
        if (u.getAccountType() != AccountType.STAFF) {
            throw BusinessException.badRequest("NOT_STAFF", "Only staff accounts");
        }
        if (u.getRoles().stream().anyMatch(r -> Role.SUPER_ADMIN.equals(r.getCode()))) {
            throw BusinessException.forbidden("PROTECTED_ACCOUNT", "Super administrator cannot be changed here");
        }
        Instant now = Instant.now(clock);
        String temporary = temporaryPassword();
        u.changePassword(encoder.encode(temporary), now);
        u.setMustChangePassword(true);
        sessions.revokeAll(userId, now);
        String first = profiles.findByUserId(userId).map(UserProfile::getFirstName).orElse("");
        Set<String> codes = new java.util.TreeSet<>();
        u.getRoles().forEach(r -> codes.add(r.getCode()));
        audit.log(actorId, "STAFF_PASSWORD_RESET", "User", userId, null);
        sendCredentials(u.getEmail(), first, temporary, codes, true);
        return new CreatedStaff(userId, u.getEmail(), AccountDeletionService.maskEmail(u.getEmail()));
    }

    private void sendCredentials(String email, String firstName, String temporary, Set<String> roleCodes, boolean reset) {
        String body = "Bonjour " + (firstName == null ? "" : firstName) + ",\n\n"
                + (reset ? "Un nouveau mot de passe provisoire a été créé pour votre accès à la console KIFAA."
                         : "Un accès à la console d'administration KIFAA vient de vous être créé.")
                + "\n\nIdentifiant : " + email
                + "\nMot de passe provisoire : " + temporary
                + "\nRôle(s) : " + String.join(", ", new java.util.TreeSet<>(roleCodes))
                + "\n\nConnectez-vous sur " + loginUrl + " : vous devrez immédiatement choisir votre propre mot de passe. "
                + "Vous ne verrez que les espaces correspondant aux tâches qui vous sont confiées."
                + "\n\nNe communiquez ce mot de passe à personne. Si vous n'attendiez pas ce message, ignorez-le.";
        sender.sendEmail(email, reset ? "KIFAA - nouveau mot de passe provisoire" : "KIFAA - votre accès à la console", body);
    }

    /** Mot de passe provisoire robuste, sans suite de 6 chiffres (qui serait présentée comme un code dans l'e-mail). */
    private static String temporaryPassword() {
        String t;
        do {
            t = "Kf-" + Hashing.alnumCode(6) + "-" + Hashing.alnumCode(6) + "9a";
        } while (t.matches(".*\\d{6}.*"));
        return t;
    }

    /** Rôles (tâches) d'un membre du personnel. Ses sessions sont fermées : les nouveaux droits s'appliquent tout de suite. */
    @Transactional
    public void updateStaffRoles(Long actorId, Long userId, Set<String> roleCodes) {
        if (roleCodes.isEmpty() || !STAFF_ROLES.containsAll(roleCodes)) {
            throw BusinessException.badRequest("INVALID_ROLES", "Allowed roles: " + STAFF_ROLES);
        }
        User u = staffTarget(userId);
        Set<String> before = new java.util.TreeSet<>();
        u.getRoles().forEach(r -> before.add(r.getCode()));
        u.getRoles().clear();
        for (String code : roleCodes) {
            u.getRoles().add(roles.findByCode(code).orElseThrow());
        }
        Instant now = Instant.now(clock);
        u.touch(now);
        sessions.revokeAll(userId, now);
        audit.log(actorId, "STAFF_ROLES_CHANGED", "User", userId, "before=" + before + " after=" + new java.util.TreeSet<>(roleCodes));
    }

    /** Retrait définitif de l'accès : plus aucun rôle, compte fermé, sessions closes. L'historique reste consultable. */
    @Transactional
    public void removeStaffAccess(Long actorId, Long userId, String reason) {
        User u = staffTarget(userId);
        if (actorId != null && actorId.equals(userId)) {
            throw BusinessException.badRequest("CANNOT_CHANGE_OWN_STATUS", "You cannot remove your own access");
        }
        Set<String> before = new java.util.TreeSet<>();
        u.getRoles().forEach(r -> before.add(r.getCode()));
        u.getRoles().clear();
        Instant now = Instant.now(clock);
        u.setStatus(User.Status.CLOSED);
        u.touch(now);
        sessions.revokeAll(userId, now);
        audit.log(actorId, "STAFF_ACCESS_REMOVED", "User", userId, "roles=" + before + " reason=" + reason);
    }

    @Transactional(readOnly = true)
    public User staffMember(Long userId) {
        User u = users.findById(userId).orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "User not found"));
        if (u.getAccountType() != AccountType.STAFF) {
            throw BusinessException.badRequest("NOT_STAFF", "Only staff accounts");
        }
        u.getRoles().size();
        return u;
    }

    @Transactional(readOnly = true)
    public UserProfile profile(Long userId) {
        return profiles.findByUserId(userId).orElse(null);
    }

    @Transactional(readOnly = true)
    public java.util.List<com.kifaa.identityaccess.domain.UserSession> sessionsOf(Long userId) {
        return sessions.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional(readOnly = true)
    public Page<com.kifaa.shared.audit.AuditLog> activity(Long userId, String filter, Pageable pageable) {
        return audit.byActor(userId, filter, pageable);
    }

    private User staffTarget(Long userId) {
        User u = users.findById(userId).orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "User not found"));
        if (u.getAccountType() != AccountType.STAFF) {
            throw BusinessException.badRequest("NOT_STAFF", "Only staff accounts");
        }
        if (u.getRoles().stream().anyMatch(r -> Role.SUPER_ADMIN.equals(r.getCode()))) {
            throw BusinessException.forbidden("PROTECTED_ACCOUNT", "Super administrator cannot be changed here");
        }
        return u;
    }

    /** Service client : débloque un compte bloqué ou verrouillé après des échecs de connexion répétés. */
    @Transactional
    public void unblockLogin(Long actorId, Long userId, String reason) {
        User u = users.findById(userId).orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "User not found"));
        Instant now = Instant.now(clock);
        boolean wasBlocked = u.isLoginBlocked();
        u.unblockLogin(now);
        audit.log(actorId, "USER_LOGIN_UNBLOCKED", "User", userId, "wasBlocked=" + wasBlocked + " reason=" + reason);
    }

    @Transactional
    public void setStatus(Long actorId, Long userId, User.Status status, String reason) {
        setStatus(actorId, userId, status, reason, true);
    }

    /** canManageStaff : seul le super administrateur (STAFF_MANAGE) bloque ou réactive l'accès d'un membre du personnel. */
    @Transactional
    public void setStatus(Long actorId, Long userId, User.Status status, String reason, boolean canManageStaff) {
        users.findById(userId).filter(t -> t.getAccountType() == AccountType.STAFF && !canManageStaff).ifPresent(t -> {
            throw BusinessException.forbidden("SUPER_ADMIN_REQUIRED", "Only the super administrator can change staff access");
        });
        if (actorId.equals(userId)) {
            throw BusinessException.badRequest("CANNOT_CHANGE_OWN_STATUS", "You cannot change your own status");
        }
        User u = users.findById(userId).orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "User not found"));
        if (u.getRoles().stream().anyMatch(r -> Role.SUPER_ADMIN.equals(r.getCode()))) {
            throw BusinessException.forbidden("PROTECTED_ACCOUNT", "Super administrator cannot be suspended here");
        }
        Instant now = Instant.now(clock);
        u.setStatus(status);
        u.touch(now);
        if (status != User.Status.ACTIVE) {
            sessions.revokeAll(userId, now); // révocation immédiate des accès
        }
        audit.log(actorId, "USER_STATUS_CHANGED", "User", userId, "status=" + status + " reason=" + reason);
    }
}
