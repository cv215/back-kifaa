package com.kifaa.delivery.arrival;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class WakacmSignatureTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final String PATH = "/api/v1/integrations/wakacm/arrivals";
    private final byte[] body = "{\"lat\":4.05}".getBytes(StandardCharsets.UTF_8);

    @Test
    void acceptsAValidSignature() {
        long now = 1_800_000_000L;
        String sig = WakacmSignature.sign(SECRET, now, "POST", PATH, body);
        assertThat(WakacmSignature.verify(SECRET, String.valueOf(now), sig, "POST", PATH, body, now + 10)).isTrue();
    }

    /** Même vecteur que le test côté MyWakaCM : les deux serveurs doivent produire la même signature. */
    @Test
    void matchesTheSharedReferenceVector() {
        assertThat(WakacmSignature.sign(SECRET, 1_800_000_000L, "POST", PATH, body)).isEqualTo("1a572e4ed7162efc46fa3fa2663632cef0623a140b5be9539a57aa0f15d271c0");
    }

    @Test
    void rejectsTamperedBodyWrongSecretOrOldTimestamp() {
        long now = 1_800_000_000L;
        String sig = WakacmSignature.sign(SECRET, now, "POST", PATH, body);
        byte[] other = "{\"lat\":4.06}".getBytes(StandardCharsets.UTF_8);
        assertThat(WakacmSignature.verify(SECRET, String.valueOf(now), sig, "POST", PATH, other, now)).isFalse();
        assertThat(WakacmSignature.verify(SECRET + "x", String.valueOf(now), sig, "POST", PATH, body, now)).isFalse();
        assertThat(WakacmSignature.verify(SECRET, String.valueOf(now), sig, "POST", PATH + "/x", body, now)).isFalse();
        assertThat(WakacmSignature.verify(SECRET, String.valueOf(now), sig, "POST", PATH, body, now + 301)).isFalse();
        assertThat(WakacmSignature.verify(SECRET, null, sig, "POST", PATH, body, now)).isFalse();
    }
}
