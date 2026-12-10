package com.kifaa.notification.push;

import com.kifaa.shared.crypto.DataEncryptionService;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Notifications push « comme WhatsApp » : affichées par le téléphone ou l'ordinateur même quand KIFAA est fermé.
 * <ul>
 *   <li>Contenu chiffré de bout en bout pour le navigateur (RFC 8291) et envoi signé (VAPID, RFC 8292) ;</li>
 *   <li>seuls les services push connus sont contactés (Google, Mozilla, Microsoft, Apple) : pas de requête
 *       vers une adresse arbitraire fournie par un client (protection SSRF) ;</li>
 *   <li>envoi après validation de la transaction base de données, en arrière-plan : une erreur ou une lenteur
 *       du service push ne bloque jamais l'opération ;</li>
 *   <li>abonnement expiré (404 / 410) : supprimé automatiquement.</li>
 * </ul>
 */
@Service
public class WebPushService {

    private static final Logger log = LoggerFactory.getLogger(WebPushService.class);
    /** Hôtes des services push des navigateurs (suffixes). */
    private static final List<String> PUSH_HOSTS = List.of("fcm.googleapis.com", "android.googleapis.com",
            "push.services.mozilla.com", "notify.windows.com", "push.apple.com");
    private static final int MAX_SUBSCRIPTIONS_PER_USER = 10;
    private static final Set<Integer> GONE = Set.of(404, 410);

    public record Message(String title, String body, String url, String tag) {
    }

    private final PushSubscriptionRepository subscriptions;
    private final WebPushKeyRepository keys;
    private final DataEncryptionService crypto;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final String subject;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "web-push");
        t.setDaemon(true);
        return t;
    });
    private volatile KeyPair vapid;
    private volatile String vapidPublic;

    public WebPushService(PushSubscriptionRepository subscriptions, WebPushKeyRepository keys, DataEncryptionService crypto,
                          PlatformTransactionManager txManager, Clock clock,
                          @Value("${kifaa.push.subject:}") String subject, @Value("${kifaa.mail.from:}") String mailFrom,
                          @Value("${spring.mail.username:}") String mailUser) {
        this.subscriptions = subscriptions;
        this.keys = keys;
        this.crypto = crypto;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
        // Contact exigé par les services push (Apple le vérifie) : KIFAA_PUSH_SUBJECT, sinon l'adresse d'expédition des e-mails.
        this.subject = subject != null && !subject.isBlank() ? subject.trim()
                : mailFrom != null && mailFrom.contains("@") ? "mailto:" + mailFrom.trim()
                : mailUser != null && mailUser.contains("@") ? "mailto:" + mailUser.trim() : "mailto:notifications@kifaa.invalid";
    }

    /** Clé publique VAPID transmise au navigateur pour s'abonner (générée et conservée au premier appel). */
    public String publicKey() {
        ensureKeys();
        return vapidPublic;
    }

    @Transactional
    public void subscribe(Long userId, String endpoint, String p256dh, String auth, String userAgent) {
        URI uri = allowedEndpoint(endpoint);
        try {
            if (WebPushCrypto.unb64(auth).length != 16) {
                throw new GeneralSecurityException("auth");
            }
            WebPushCrypto.publicFromRaw(WebPushCrypto.unb64(p256dh));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw BusinessException.badRequest("PUSH_SUBSCRIPTION_INVALID", "Invalid subscription keys");
        }
        String ua = userAgent == null ? null : userAgent.substring(0, Math.min(255, userAgent.length()));
        Instant now = Instant.now(clock);
        String hash = Hashing.sha256Hex(uri.toString());
        subscriptions.findByEndpointHash(hash).ifPresentOrElse(s -> s.reassign(userId, p256dh, auth, ua, now), () -> {
            if (subscriptions.countByUserId(userId) >= MAX_SUBSCRIPTIONS_PER_USER) {
                // Le plus ancien appareil laisse sa place : pas d'accumulation sans limite.
                subscriptions.findByUserId(userId).stream().findFirst().ifPresent(subscriptions::delete);
            }
            subscriptions.save(new PushSubscription(userId, uri.toString(), hash, p256dh, auth, ua, now));
        });
    }

    /** Désabonnement (désactivation ou déconnexion) : seul le propriétaire de l'abonnement peut le retirer. */
    @Transactional
    public void unsubscribe(Long userId, String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return;
        }
        subscriptions.findByEndpointHash(Hashing.sha256Hex(endpoint.trim()))
                .filter(s -> s.getUserId().equals(userId)).ifPresent(subscriptions::delete);
    }

    @Transactional(readOnly = true)
    public boolean hasSubscription(Long userId, String endpoint) {
        return endpoint != null && subscriptions.findByEndpointHash(Hashing.sha256Hex(endpoint.trim()))
                .filter(s -> s.getUserId().equals(userId)).isPresent();
    }

    /** Programme l'envoi à tous les appareils de l'utilisateur, après validation de l'opération en cours. */
    public void sendToUser(Long userId, Message message) {
        Runnable job = () -> executor.execute(() -> deliver(userId, message));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    job.run();
                }
            });
        } else {
            job.run();
        }
    }

    private void deliver(Long userId, Message m) {
        try {
            List<PushSubscription> list = tx.execute(s -> subscriptions.findByUserId(userId));
            if (list == null || list.isEmpty()) {
                return;
            }
            ensureKeys();
            byte[] payload = ("{\"title\":\"" + json(m.title()) + "\",\"body\":\"" + json(m.body()) + "\",\"url\":\""
                    + json(m.url()) + "\",\"tag\":\"" + json(m.tag()) + "\"}").getBytes(StandardCharsets.UTF_8);
            for (PushSubscription s : list) {
                sendOne(s, payload);
            }
        } catch (RuntimeException e) {
            log.warn("[PUSH] delivery failed for user {}: {}", userId, e.getMessage());
        }
    }

    private void sendOne(PushSubscription s, byte[] payload) {
        try {
            HttpRequest req = buildRequest(s.getEndpoint(), s.getP256dh(), s.getAuthSecret(), payload, subject, vapid, vapidPublic,
                    Instant.now(clock));
            int status = http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status >= 200 && status < 300) {
                tx.executeWithoutResult(t -> subscriptions.findById(s.getId()).ifPresent(x -> x.succeeded(Instant.now(clock))));
            } else if (GONE.contains(status)) {
                tx.executeWithoutResult(t -> subscriptions.findById(s.getId()).ifPresent(subscriptions::delete));
                log.info("[PUSH] expired subscription {} removed", s.getId());
            } else {
                log.warn("[PUSH] push service answered {} for subscription {}", status, s.getId());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("[PUSH] send failed for subscription {}: {}", s.getId(), e.getMessage());
        }
    }

    /** Requête Web Push complète (chiffrement + jeton VAPID) ; isolée pour l'essai réel contre un service push. */
    static HttpRequest buildRequest(String endpoint, String p256dh, String auth, byte[] payload, String subject, KeyPair vapid,
                                    String vapidPublic, Instant now) throws GeneralSecurityException {
        URI uri = allowedEndpoint(endpoint);
        String audience = uri.getScheme() + "://" + uri.getHost();
        String jwt = WebPushCrypto.vapidJwt(audience, subject, now.plusSeconds(12 * 3600).getEpochSecond(), vapid.getPrivate());
        byte[] body = WebPushCrypto.encrypt(payload, WebPushCrypto.unb64(p256dh), WebPushCrypto.unb64(auth));
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                .header("TTL", "86400").header("Urgency", "high")
                .header("Content-Encoding", "aes128gcm").header("Content-Type", "application/octet-stream")
                .header("Authorization", "vapid t=" + jwt + ", k=" + vapidPublic)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
    }

    private synchronized void ensureKeys() {
        if (vapid != null) {
            return;
        }
        tx.executeWithoutResult(t -> {
            try {
                WebPushKey k = keys.findById(1).orElse(null);
                if (k == null) {
                    KeyPair kp = WebPushCrypto.newKeyPair();
                    k = keys.save(new WebPushKey(WebPushCrypto.b64(WebPushCrypto.rawPublic((ECPublicKey) kp.getPublic())),
                            crypto.encrypt(WebPushCrypto.b64(WebPushCrypto.rawPrivate((ECPrivateKey) kp.getPrivate()))),
                            Instant.now(clock)));
                    log.info("[PUSH] VAPID key pair generated");
                }
                byte[] pub = WebPushCrypto.unb64(k.getPublicKey());
                byte[] priv = WebPushCrypto.unb64(crypto.decrypt(k.getPrivateKeyEnc()));
                vapid = new KeyPair(WebPushCrypto.publicFromRaw(pub), WebPushCrypto.privateFromRaw(priv));
                vapidPublic = k.getPublicKey();
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("Invalid VAPID key", e);
            }
        });
    }

    /** HTTPS, port par défaut, hôte d'un service push connu : sinon refus. */
    static URI allowedEndpoint(String endpoint) {
        try {
            URI uri = URI.create(endpoint == null ? "" : endpoint.trim());
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
            boolean known = PUSH_HOSTS.stream().anyMatch(h -> host.equals(h) || host.endsWith("." + h));
            if (!"https".equals(uri.getScheme()) || uri.getPort() != -1 || uri.getUserInfo() != null || !known
                    || uri.toString().length() > 1000) {
                throw BusinessException.badRequest("PUSH_ENDPOINT_NOT_ALLOWED", "Unknown push service");
            }
            return uri;
        } catch (IllegalArgumentException e) {
            throw BusinessException.badRequest("PUSH_ENDPOINT_NOT_ALLOWED", "Unknown push service");
        }
    }

    private static String json(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.toString();
    }
}
