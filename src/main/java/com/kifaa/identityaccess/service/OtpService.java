package com.kifaa.identityaccess.service;

import com.kifaa.identityaccess.domain.OtpChallenge;
import com.kifaa.identityaccess.domain.OtpChallenge.Channel;
import com.kifaa.identityaccess.domain.OtpChallenge.Purpose;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.OtpChallengeRepository;
import com.kifaa.notification.NotificationSender;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** OTP à 6 chiffres : stockés hachés, expiration, nombre d'essais limité, anti-spam d'envoi. */
@Service
public class OtpService {

    private static final int MAX_SENDS_PER_HOUR = 5;

    private final OtpChallengeRepository repository;
    private final NotificationSender sender;
    private final KifaaProperties props;
    private final Clock clock;

    public OtpService(OtpChallengeRepository repository, NotificationSender sender, KifaaProperties props, Clock clock) {
        this.repository = repository;
        this.sender = sender;
        this.props = props;
        this.clock = clock;
    }

    @Transactional
    public OtpChallenge issue(User user, Purpose purpose, Channel channel, String context) {
        return issue(user, purpose, channel, context, null, null);
    }

    /**
     * Variante avec un objet et un détail propres à l'opération (ex. retrait : montant et numéro masqué).
     * Le détail est placé après le code et ne doit pas contenir de suite de 6 chiffres (l'e-mail met en avant le premier code trouvé).
     */
    @Transactional
    public OtpChallenge issue(User user, Purpose purpose, Channel channel, String context, String subject, String detail) {
        Instant now = Instant.now(clock);
        if (repository.countRecent(user.getId(), purpose, now.minusSeconds(3600)) >= MAX_SENDS_PER_HOUR) {
            throw new BusinessException("OTP_TOO_MANY_REQUESTS", HttpStatus.TOO_MANY_REQUESTS, "Too many codes requested");
        }
        // un seul code actif par usage : les anciens sont consommés
        repository.findFirstByUserIdAndPurposeAndConsumedAtIsNullOrderByCreatedAtDesc(user.getId(), purpose)
                .ifPresent(o -> o.consume(now));
        channel = deliverable(user, purpose, channel);
        String code = Hashing.numericCode(6);
        OtpChallenge challenge = repository.save(new OtpChallenge(user.getId(), purpose, channel, context,
                Hashing.sha256Hex(user.getId() + ":" + code), now, now.plusSeconds(props.security().otpTtlMinutes() * 60L)));
        String text = "KIFAA : votre code est " + code + " (valable " + props.security().otpTtlMinutes()
                + " min). Ne le communiquez à personne. / Your KIFAA code is " + code + ". Never share it."
                + (detail == null ? "" : "\n\n" + detail);
        if (channel == Channel.EMAIL) {
            sender.sendEmail(user.getEmail(), subject == null ? "KIFAA - code de vérification" : subject, text);
        } else {
            sender.sendSms(user.getPhone(), text);
        }
        return challenge;
    }

    /** Un prestataire SMS réel est-il branché ? */
    public boolean smsAvailable() {
        return sender.smsAvailable();
    }

    /**
     * Canal réellement utilisé : tant qu'aucun prestataire SMS n'est branché, un code prévu par SMS part par e-mail
     * (adresse du compte) au lieu d'être perdu. Exception : la vérification du téléphone, qui doit prouver la possession
     * du numéro, reste par SMS.
     */
    public Channel deliverable(User user, Purpose purpose, Channel wanted) {
        if (wanted == Channel.SMS && !sender.smsAvailable() && purpose != Purpose.PHONE_VERIFICATION
                && user.getEmail() != null && !user.getEmail().isBlank()) {
            return Channel.EMAIL;
        }
        return wanted;
    }

    /** Vérifie et consomme le code. Le contexte (ex. deviceId) doit correspondre. */
    @Transactional(noRollbackFor = BusinessException.class)
    public void verify(User user, Purpose purpose, String code, String expectedContext) {
        Instant now = Instant.now(clock);
        OtpChallenge c = repository.findFirstByUserIdAndPurposeAndConsumedAtIsNullOrderByCreatedAtDesc(user.getId(), purpose)
                .orElseThrow(() -> BusinessException.badRequest("OTP_INVALID", "Invalid or expired code"));
        if (!c.usable(now, props.security().otpMaxAttempts())) {
            throw BusinessException.badRequest("OTP_INVALID", "Invalid or expired code");
        }
        if (expectedContext != null && !expectedContext.equals(c.getContext())) {
            throw BusinessException.badRequest("OTP_INVALID", "Invalid or expired code");
        }
        if (code == null || !Hashing.constantTimeEquals(c.getCodeHash(), Hashing.sha256Hex(user.getId() + ":" + code))) {
            c.failedAttempt();
            throw BusinessException.badRequest("OTP_INVALID", "Invalid or expired code");
        }
        c.consume(now);
    }
}
