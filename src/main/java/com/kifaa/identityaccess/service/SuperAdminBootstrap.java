package com.kifaa.identityaccess.service;

import com.kifaa.identityaccess.domain.Role;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.User.AccountType;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.RoleRepository;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.KifaaProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Crée le compte super administrateur au premier démarrage à partir des variables
 * KIFAA_SUPERADMIN_* du fichier .env. Aucun mot de passe n'est écrit dans le code ni dans les migrations.
 * Le mot de passe initial doit être changé à la première connexion (must_change_password).
 * Si un super administrateur existe déjà, rien n'est modifié.
 */
@Component
public class SuperAdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SuperAdminBootstrap.class);

    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final RoleRepository roles;
    private final PasswordEncoder encoder;
    private final AuthService authService;
    private final AuditService audit;
    private final KifaaProperties props;
    private final Clock clock;

    public SuperAdminBootstrap(UserRepository users, UserProfileRepository profiles, RoleRepository roles,
                               PasswordEncoder encoder, AuthService authService, AuditService audit,
                               KifaaProperties props, Clock clock) {
        this.users = users;
        this.profiles = profiles;
        this.roles = roles;
        this.encoder = encoder;
        this.authService = authService;
        this.audit = audit;
        this.props = props;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (users.existsWithRole(Role.SUPER_ADMIN)) {
            log.info("Super administrator already present: bootstrap skipped");
            return;
        }
        var b = props.bootstrap();
        if (isBlank(b.superAdminEmail()) || isBlank(b.superAdminPassword()) || isBlank(b.superAdminPhone())) {
            log.warn("No super administrator and KIFAA_SUPERADMIN_* variables missing: none created");
            return;
        }
        if (b.superAdminPassword().length() < 12) {
            throw new IllegalStateException("KIFAA_SUPERADMIN_PASSWORD must be at least 12 characters");
        }
        Instant now = Instant.now(clock);
        User u = new User(authService.newUserCode(), authService.newReferralCode(),
                b.superAdminEmail().trim().toLowerCase(Locale.ROOT), AuthService.normalizePhone(b.superAdminPhone()),
                encoder.encode(b.superAdminPassword()), AccountType.STAFF, now);
        u.setEmailVerified(true);
        u.setPhoneVerified(true);
        u.setMustChangePassword(true);
        u.getRoles().add(roles.findByCode(Role.SUPER_ADMIN).orElseThrow());
        users.save(u);
        profiles.save(new UserProfile(u.getId(), b.superAdminFirstName(), b.superAdminLastName(), "CM", "Yaoundé", "fr", now));
        audit.log(null, "SUPER_ADMIN_BOOTSTRAPPED", "User", u.getId(), "email=" + u.getEmail());
        log.info("Super administrator created: {} (password change required at first login)",
                com.kifaa.notification.MailNotificationSender.mask(u.getEmail()));
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
