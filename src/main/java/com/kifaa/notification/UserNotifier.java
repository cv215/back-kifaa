package com.kifaa.notification;

import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.notification.push.WebPushService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Notifications aux utilisateurs : e-mail (NotificationSender) et notification push sur chaque appareil abonné
 * (affichée comme un message WhatsApp, même application fermée ; un appui ouvre la page concernée).
 * Un échec d'envoi ne bloque jamais l'opération financière.
 */
@Component
public class UserNotifier {

    private static final Logger log = LoggerFactory.getLogger(UserNotifier.class);
    private static final int PUSH_BODY_MAX = 500;

    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final NotificationSender sender;
    private final WebPushService push;

    public UserNotifier(UserRepository users, UserProfileRepository profiles, NotificationSender sender, WebPushService push) {
        this.users = users;
        this.profiles = profiles;
        this.sender = sender;
        this.push = push;
    }

    public void notify(Long userId, String subject, String body) {
        notifyAt("/app", userId, subject, body);
    }

    /** url : page de l'application ouverte quand l'utilisateur touche la notification. */
    public void notifyAt(String url, Long userId, String subject, String body) {
        notifyAt(url, userId, subject, body, body);
    }

    /** pushBody : aperçu plus riche réservé à la notification push (chiffrée de bout en bout), absent de l'e-mail. */
    public void notifyAt(String url, Long userId, String subject, String body, String pushBody) {
        try {
            users.findById(userId).ifPresent(u -> sender.sendEmail(u.getEmail(), "KIFAA - " + subject, body));
        } catch (RuntimeException e) {
            log.warn("Notification failed for user {}: {}", userId, e.getMessage());
        }
        try {
            // Les sujets sont bilingues « Français / English » : la notification push ne garde que la langue de l'utilisateur.
            boolean en = profiles.findByUserId(userId).map(UserProfile::getPreferredLanguage).map("en"::equalsIgnoreCase).orElse(false);
            String[] parts = subject.split(" / ", 2);
            String title = parts.length == 2 ? parts[en ? 1 : 0] : subject;
            String text = pushBody == null ? "" : pushBody.length() > PUSH_BODY_MAX ? pushBody.substring(0, PUSH_BODY_MAX - 1) + "…" : pushBody;
            push.sendToUser(userId, new WebPushService.Message(title, text, url, url));
        } catch (RuntimeException e) {
            log.warn("Push notification failed for user {}: {}", userId, e.getMessage());
        }
    }
}
