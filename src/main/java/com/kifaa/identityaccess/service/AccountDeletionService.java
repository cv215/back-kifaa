package com.kifaa.identityaccess.service;

import com.kifaa.document.StorageService;
import com.kifaa.identityaccess.domain.OtpChallenge.Channel;
import com.kifaa.identityaccess.domain.OtpChallenge.Purpose;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.TrustedDeviceRepository;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.kyc.repository.BusinessProfileRepository;
import com.kifaa.ledger.service.WalletService;
import com.kifaa.notification.NotificationSender;
import com.kifaa.notification.push.PushSubscriptionRepository;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transaction.domain.TransactionStatus;
import com.kifaa.transaction.repository.TransactionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Suppression du compte par son titulaire (client, fournisseur, entreprise) :
 * <ol>
 *   <li>vérification qu'aucun engagement n'est en cours (transaction non terminée, fonds sur le compte) ;</li>
 *   <li>code envoyé par e-mail, puis confirmation avec ce code ;</li>
 *   <li>compte désactivé immédiatement (sessions fermées, notifications coupées) mais conservé 30 jours :
 *       une reconnexion avec le mot de passe pendant ce délai le restaure ;</li>
 *   <li>à l'échéance, données personnelles anonymisées. Les écritures financières, transactions, journaux d'audit
 *       et pièces KYC sont conservés (obligations légales) et ne désignent plus qu'un compte « supprimé ».</li>
 * </ol>
 * Les comptes du personnel ne peuvent pas être supprimés ici.
 */
@Service
public class AccountDeletionService {

    public static final int GRACE_DAYS = 30;
    private static final Logger log = LoggerFactory.getLogger(AccountDeletionService.class);
    private static final EnumSet<TransactionStatus> IN_PROGRESS = EnumSet.of(TransactionStatus.PENDING_ACCEPTANCE,
            TransactionStatus.AWAITING_PAYMENT, TransactionStatus.FUNDED, TransactionStatus.SHIPPED,
            TransactionStatus.RECEIVED, TransactionStatus.DISPUTED);
    private static final DateTimeFormatter DATE_FR = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.FRENCH)
            .withZone(ZoneId.of("Africa/Douala"));

    /** Ce qui empêche la suppression (tout doit être à zéro). */
    public record Check(boolean allowed, long transactionsInProgress, long available, long blocked, long pendingPayout,
                        long referral, int graceDays) {
    }

    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final BusinessProfileRepository businessProfiles;
    private final UserSessionRepository sessions;
    private final TrustedDeviceRepository devices;
    private final PushSubscriptionRepository pushSubscriptions;
    private final TransactionRepository transactions;
    private final WalletService wallet;
    private final OtpService otp;
    private final NotificationSender sender;
    private final StorageService storage;
    private final PasswordEncoder encoder;
    private final AuditService audit;
    private final Clock clock;

    public AccountDeletionService(UserRepository users, UserProfileRepository profiles, BusinessProfileRepository businessProfiles,
                                  UserSessionRepository sessions, TrustedDeviceRepository devices,
                                  PushSubscriptionRepository pushSubscriptions, TransactionRepository transactions,
                                  WalletService wallet, OtpService otp, NotificationSender sender, StorageService storage,
                                  PasswordEncoder encoder, AuditService audit, Clock clock) {
        this.users = users;
        this.profiles = profiles;
        this.businessProfiles = businessProfiles;
        this.sessions = sessions;
        this.devices = devices;
        this.pushSubscriptions = pushSubscriptions;
        this.transactions = transactions;
        this.wallet = wallet;
        this.otp = otp;
        this.sender = sender;
        this.storage = storage;
        this.encoder = encoder;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Check check(Long userId) {
        User u = owner(userId);
        return check(u);
    }

    /** Étape 1 : code envoyé par e-mail (refusé tant qu'un engagement est en cours). Renvoie l'adresse masquée. */
    @Transactional
    public String sendCode(Long userId) {
        User u = owner(userId);
        requireAllowed(check(u));
        otp.issue(u, Purpose.ACCOUNT_DELETION, Channel.EMAIL, null, "KIFAA - confirmation de suppression du compte",
                "Vous avez demandé la suppression de votre compte KIFAA. Si ce n'est pas vous, ne communiquez ce code à "
                        + "personne et changez votre mot de passe. / You asked to delete your KIFAA account.");
        audit.log(userId, "ACCOUNT_DELETION_CODE_SENT", "User", userId, null);
        return maskEmail(u.getEmail());
    }

    /** Étape 2 : code valide → compte désactivé et conservé 30 jours. Renvoie la date de suppression définitive. */
    @Transactional(noRollbackFor = BusinessException.class)
    public Instant confirm(Long userId, String code) {
        User u = owner(userId);
        requireAllowed(check(u));
        otp.verify(u, Purpose.ACCOUNT_DELETION, code, null);
        Instant now = Instant.now(clock);
        Instant scheduled = now.plusSeconds(GRACE_DAYS * 86400L);
        u.requestDeletion(now, scheduled);
        int revoked = sessions.revokeAll(userId, now);
        pushSubscriptions.deleteByUserId(userId);
        audit.log(userId, "ACCOUNT_DELETION_REQUESTED", "User", userId, "scheduledAt=" + scheduled + " revokedSessions=" + revoked);
        String email = u.getEmail();
        String date = DATE_FR.format(scheduled);
        afterCommit(() -> sender.sendEmail(email, "KIFAA - suppression de votre compte programmée",
                "Votre compte KIFAA est désactivé et sera définitivement supprimé le " + date + ".\n\n"
                        + "Vous avez changé d'avis ? Reconnectez-vous avec votre identifiant et votre mot de passe avant "
                        + "cette date : votre compte sera récupéré tel quel.\n\n"
                        + "Si vous n'êtes pas à l'origine de cette demande, reconnectez-vous immédiatement et changez votre mot de passe."));
        return scheduled;
    }

    /** Reconnexion pendant le délai de grâce (mot de passe déjà vérifié par l'appelant) : compte réactivé. */
    @Transactional
    public void restore(User u) {
        if (u.getStatus() != User.Status.PENDING_DELETION) {
            return;
        }
        Instant now = Instant.now(clock);
        u.cancelDeletion(now);
        audit.log(u.getId(), "ACCOUNT_DELETION_CANCELLED", "User", u.getId(), null);
        String email = u.getEmail();
        afterCommit(() -> sender.sendEmail(email, "KIFAA - compte récupéré",
                "Bonne nouvelle : la suppression de votre compte KIFAA est annulée. Vous pouvez continuer à l'utiliser normalement."));
    }

    /** Fin du délai de grâce : anonymisation (appelée par la tâche planifiée, un compte par transaction). */
    @Transactional
    public boolean purge(Long userId) {
        User u = users.findById(userId).orElse(null);
        Instant now = Instant.now(clock);
        if (u == null || u.getStatus() != User.Status.PENDING_DELETION || u.getDeletionScheduledAt() == null
                || u.getDeletionScheduledAt().isAfter(now)) {
            return false;
        }
        u.anonymize(encoder.encode(Hashing.randomToken(32)), now); // mot de passe aléatoire jamais communiqué
        profiles.findByUserId(userId).map(p -> p.anonymize(now)).ifPresent(key -> afterCommit(() -> {
            try {
                storage.delete(key);
            } catch (RuntimeException e) {
                log.warn("Could not delete avatar of closed account {}: {}", userId, e.getMessage());
            }
        }));
        businessProfiles.findByUserId(userId).ifPresent(b -> b.anonymize());
        devices.deleteAll(devices.findByUserIdOrderByLastSeenAtDesc(userId));
        pushSubscriptions.deleteByUserId(userId);
        sessions.revokeAll(userId, now);
        audit.log(null, "ACCOUNT_DELETED", "User", userId, "personal data anonymized after " + GRACE_DAYS + " days");
        return true;
    }

    @Transactional(readOnly = true)
    public List<Long> due() {
        return users.findTop100ByStatusAndDeletionScheduledAtLessThanEqual(User.Status.PENDING_DELETION, Instant.now(clock))
                .stream().map(User::getId).toList();
    }

    private Check check(User u) {
        long tx = transactions.countForUserInStatuses(u.getId(), IN_PROGRESS);
        var b = wallet.balances(u.getId());
        boolean ok = tx == 0 && b.available() == 0 && b.blocked() == 0 && b.pendingPayout() == 0 && b.referral() == 0;
        return new Check(ok, tx, b.available(), b.blocked(), b.pendingPayout(), b.referral(), GRACE_DAYS);
    }

    private static void requireAllowed(Check c) {
        if (!c.allowed()) {
            throw new BusinessException("ACCOUNT_DELETION_BLOCKED", HttpStatus.CONFLICT,
                    "Finish your transactions and empty your balances before deleting the account")
                    .withDetail("transactions", Long.toString(c.transactionsInProgress()))
                    .withDetail("balance", Long.toString(c.available() + c.blocked() + c.pendingPayout() + c.referral()));
        }
    }

    private User owner(Long userId) {
        User u = users.findById(userId).orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "Not found"));
        if (u.getAccountType() == User.AccountType.STAFF) {
            throw BusinessException.forbidden("STAFF_ACCOUNT_DELETION_FORBIDDEN", "Staff accounts are managed by administrators");
        }
        if (u.getStatus() != User.Status.ACTIVE) {
            throw BusinessException.conflict("ACCOUNT_NOT_ACTIVE", "Account is not active");
        }
        return u;
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        r.run();
                    } catch (RuntimeException e) {
                        log.warn("Post-commit action failed: {}", e.getMessage());
                    }
                }
            });
        } else {
            r.run();
        }
    }

    static String maskEmail(String email) {
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + email.substring(Math.max(0, at));
        }
        return email.charAt(0) + "***" + email.charAt(at - 1) + email.substring(at);
    }
}
