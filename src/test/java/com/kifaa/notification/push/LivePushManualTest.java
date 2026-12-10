package com.kifaa.notification.push;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Instant;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Essai réel, manuel : envoi vers un vrai service push (abonnement créé par un vrai navigateur).
 * Ignoré par défaut ; lancé seulement avec PUSH_LIVE_FILE (fichier endpoint / p256dh / auth / clés VAPID).
 */
@EnabledIfEnvironmentVariable(named = "PUSH_LIVE_FILE", matches = ".+")
class LivePushManualTest {

    @Test
    void realPushServiceAcceptsOurMessage() throws Exception {
        Properties p = new Properties();
        p.load(Files.newBufferedReader(Path.of(System.getenv("PUSH_LIVE_FILE"))));
        KeyPair vapid = new KeyPair(WebPushCrypto.publicFromRaw(WebPushCrypto.unb64(p.getProperty("vapidPublic"))),
                WebPushCrypto.privateFromRaw(WebPushCrypto.unb64(p.getProperty("vapidPrivate"))));
        byte[] payload = "{\"title\":\"KIFAA\",\"body\":\"Essai réel\",\"url\":\"/app/transactions/1\",\"tag\":\"live\"}"
                .getBytes(StandardCharsets.UTF_8);
        var req = WebPushService.buildRequest(p.getProperty("endpoint"), p.getProperty("p256dh"), p.getProperty("auth"),
                payload, "mailto:notifications@kifaa.invalid", vapid, p.getProperty("vapidPublic"), Instant.now());
        HttpResponse<String> r = HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
        System.out.println("PUSH SERVICE STATUS " + r.statusCode() + " " + r.body());
        assertThat(r.statusCode()).isBetween(200, 299);
    }
}
