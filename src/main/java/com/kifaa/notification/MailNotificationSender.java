package com.kifaa.notification;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.UnsupportedEncodingException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * Envoi réel des e-mails par SMTP (Gmail, ou tout autre serveur SMTP), activé par MAIL_ENABLED=true.
 * Les SMS n'ont pas encore de prestataire (D19) : en développement ils restent écrits dans le journal,
 * en production leur envoi échoue explicitement plutôt que d'être perdu en silence.
 * Le contenu des messages (codes) n'est jamais écrit dans le journal par cette classe.
 */
@Component
@Primary
@ConditionalOnProperty(prefix = "kifaa.mail", name = "enabled", havingValue = "true")
public class MailNotificationSender implements NotificationSender {

    private static final Logger log = LoggerFactory.getLogger(MailNotificationSender.class);
    private static final Pattern CODE = Pattern.compile("\\b(\\d{6})\\b");

    private final JavaMailSender mail;
    private final ObjectProvider<DevLogNotificationSender> devLog;
    private final boolean prod;
    private final String from;
    private final String fromName;
    private com.kifaa.monitoring.HealthSignals signals;

    public MailNotificationSender(JavaMailSender mail, ObjectProvider<DevLogNotificationSender> devLog, Environment env,
                                  @Value("${kifaa.mail.from:}") String from,
                                  @Value("${kifaa.mail.from-name:KIFAA}") String fromName,
                                  @Value("${spring.mail.username:}") String username) {
        this.mail = mail;
        this.devLog = devLog;
        this.prod = env.acceptsProfiles(Profiles.of("prod"));
        this.from = from == null || from.isBlank() ? username : from.trim();
        this.fromName = fromName;
        if (this.from == null || this.from.isBlank()) {
            throw new IllegalStateException("MAIL_ENABLED=true mais aucune adresse d'expéditeur : renseignez MAIL_USERNAME ou MAIL_FROM");
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSignals(com.kifaa.monitoring.HealthSignals signals) {
        this.signals = signals;
    }

    @Override
    public void sendEmail(String to, String subject, String body) {
        try {
            MimeMessage message = mail.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(message, true, "UTF-8");
            h.setFrom(new InternetAddress(from, fromName, "UTF-8"));
            h.setTo(to);
            h.setSubject(subject);
            h.setText(body, html(subject, body));
            mail.send(message);
            log.info("[MAIL] e-mail « {} » envoyé à {}", subject, mask(to));
            if (signals != null) {
                signals.mailSent();
            }
        } catch (MailException | MessagingException | UnsupportedEncodingException e) {
            // Le serveur SMTP cite parfois l'adresse refusée : elle est masquée elle aussi.
            String reason = String.valueOf(e.getMessage()).replaceAll("[A-Za-z0-9._%+-]+@", "***@");
            log.error("[MAIL] échec de l'envoi à {} : {}", mask(to), reason);
            if (signals != null) {
                signals.mailFailed(reason);
            }
            DevLogNotificationSender fallback = devLog.getIfAvailable();
            if (prod || fallback == null) {
                throw new IllegalStateException("E-mail non envoyé", e);
            }
            // Développement : on n'empêche pas de tester, le message reste lisible dans le journal.
            fallback.sendEmail(to, subject, body);
        }
    }

    @Override
    public void sendSms(String to, String body) {
        DevLogNotificationSender fallback = devLog.getIfAvailable();
        if (fallback == null) {
            throw new IllegalStateException("Aucun prestataire SMS configuré (D19)");
        }
        fallback.sendSms(to, body);
    }

    /** Version HTML sobre, lisible sur mobile ; le code à usage unique est mis en avant. */
    static String html(String subject, String body) {
        Matcher m = CODE.matcher(body);
        String code = m.find() ? m.group(1) : null;
        String text = HtmlUtils.htmlEscape(body).replace("\n", "<br>");
        String codeBlock = code == null ? "" :
                "<div style=\"margin:24px 0;text-align:center\"><span style=\"display:inline-block;padding:14px 26px;border-radius:12px;"
                + "background:#E6F4EF;color:#087F68;font:700 30px/1 'Segoe UI',Arial,sans-serif;letter-spacing:8px\">" + code + "</span></div>";
        return "<!DOCTYPE html><html><body style=\"margin:0;background:#F3F6F7;padding:24px 12px;font-family:'Segoe UI',Arial,sans-serif\">"
                + "<table role=\"presentation\" width=\"100%\" style=\"max-width:520px;margin:0 auto;background:#fff;border-radius:16px;"
                + "border:1px solid #E1E8EB\"><tr><td style=\"padding:22px 26px;background:#0E2B33;border-radius:16px 16px 0 0;color:#fff;"
                + "font-weight:800;font-size:20px;letter-spacing:.5px\">KIFAA</td></tr>"
                + "<tr><td style=\"padding:26px;color:#16323A;font-size:15px;line-height:1.55\">"
                + "<h1 style=\"margin:0 0 12px;font-size:18px\">" + HtmlUtils.htmlEscape(subject) + "</h1>"
                + codeBlock
                + "<p style=\"margin:0;color:#3B5560\">" + text + "</p></td></tr>"
                + "<tr><td style=\"padding:16px 26px;border-top:1px solid #E1E8EB;color:#7A8E95;font-size:12px\">"
                + "Message automatique, merci de ne pas y répondre. Si vous n’êtes pas à l’origine de cette demande, ignorez cet e-mail."
                + "</td></tr></table></body></html>";
    }

    /** Adresse masquée pour les journaux : « j***@domaine ». */
    public static String mask(String email) {
        if (email == null) {
            return "?";
        }
        int at = email.indexOf('@');
        return at <= 1 ? "***" + (at >= 0 ? email.substring(at) : "") : email.charAt(0) + "***" + email.substring(at);
    }
}
