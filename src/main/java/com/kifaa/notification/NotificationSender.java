package com.kifaa.notification;

/**
 * Port d'envoi SMS / e-mail.
 * E-mail : envoi réel par SMTP avec MAIL_ENABLED=true (MailNotificationSender).
 * SMS : prestataire non choisi (DECISIONS_A_VALIDER.md D19) ; en développement les SMS sont écrits dans le journal.
 */
public interface NotificationSender {

    void sendEmail(String to, String subject, String body);

    void sendSms(String to, String body);

    /** true seulement si un prestataire SMS réel est branché (aucun pour l'instant : D19). */
    default boolean smsAvailable() {
        return false;
    }
}
