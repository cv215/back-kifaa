package com.kifaa.notification.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kifaa.shared.error.BusinessException;
import org.junit.jupiter.api.Test;

/** Le serveur ne contacte que les services push des navigateurs : jamais une adresse choisie par un client. */
class PushEndpointTest {

    @Test
    void knownPushServicesAreAccepted() {
        assertThat(WebPushService.allowedEndpoint("https://fcm.googleapis.com/fcm/send/abc:def").getHost()).isEqualTo("fcm.googleapis.com");
        assertThat(WebPushService.allowedEndpoint("https://updates.push.services.mozilla.com/wpush/v2/xyz")).isNotNull();
        assertThat(WebPushService.allowedEndpoint("https://web.push.apple.com/QGx")).isNotNull();
        assertThat(WebPushService.allowedEndpoint("https://wns2-par02p.notify.windows.com/w/?token=1")).isNotNull();
    }

    @Test
    void anyOtherAddressIsRefused() {
        for (String bad : new String[] {
                "http://fcm.googleapis.com/fcm/send/x",            // pas HTTPS
                "https://fcm.googleapis.com:8443/fcm/send/x",      // port non standard
                "https://evil.example/fcm.googleapis.com",         // hôte inconnu
                "https://fcm.googleapis.com.evil.example/x",       // suffixe trompeur
                "https://user@fcm.googleapis.com/x",               // identifiants dans l'URL
                "https://169.254.169.254/latest/meta-data",        // métadonnées cloud
                "https://localhost/x", "file:///etc/passwd", "" }) {
            assertThatThrownBy(() -> WebPushService.allowedEndpoint(bad)).as(bad)
                    .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("PUSH_ENDPOINT_NOT_ALLOWED");
        }
    }
}
