package com.kifaa.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * DÉVELOPPEMENT UNIQUEMENT : écrit les messages (dont les OTP) dans les logs du backend.
 * N'est jamais chargé avec le profil « prod ».
 */
@Component
@Profile("!prod")
public class DevLogNotificationSender implements NotificationSender {

    private static final Logger log = LoggerFactory.getLogger(DevLogNotificationSender.class);

    @Override
    public void sendEmail(String to, String subject, String body) {
        log.warn("[DEV-ONLY] EMAIL to={} subject=\"{}\" body=\"{}\"", to, subject, body);
    }

    @Override
    public void sendSms(String to, String body) {
        log.warn("[DEV-ONLY] SMS to={} body=\"{}\"", to, body);
    }
}
