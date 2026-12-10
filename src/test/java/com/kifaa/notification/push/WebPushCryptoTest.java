package com.kifaa.notification.push;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Signature;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Le chiffrement doit produire exactement le résultat de l'exemple officiel (RFC 8291, section 5 / annexe A). */
class WebPushCryptoTest {

    @Test
    void matchesRfc8291Example() throws Exception {
        byte[] plaintext = WebPushCrypto.unb64("V2hlbiBJIGdyb3cgdXAsIEkgd2FudCB0byBiZSBhIHdhdGVybWVsb24");
        byte[] asPublic = WebPushCrypto.unb64("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8");
        byte[] asPrivate = WebPushCrypto.unb64("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw");
        byte[] uaPublic = WebPushCrypto.unb64("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4");
        byte[] salt = WebPushCrypto.unb64("DGv6ra1nlYgDCS1FRnbzlw");
        byte[] auth = WebPushCrypto.unb64("BTBZMqHH6r4Tts7J_aSIgg");
        KeyPair as = new KeyPair(WebPushCrypto.publicFromRaw(asPublic), WebPushCrypto.privateFromRaw(asPrivate));

        byte[] body = WebPushCrypto.encrypt(plaintext, uaPublic, auth, as, salt);

        assertThat(WebPushCrypto.b64(body)).isEqualTo("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN");
    }

    @Test
    void vapidTokenIsAValidEs256Signature() throws Exception {
        KeyPair kp = WebPushCrypto.newKeyPair();
        String jwt = WebPushCrypto.vapidJwt("https://fcm.googleapis.com", "mailto:ops@example.test", 1_900_000_000L, kp.getPrivate());
        String[] parts = jwt.split(java.util.regex.Pattern.quote("."));
        assertThat(parts).hasSize(3);
        assertThat(new String(WebPushCrypto.unb64(parts[1]), StandardCharsets.UTF_8)).contains("\"aud\":\"https://fcm.googleapis.com\"");
        Signature v = Signature.getInstance("SHA256withECDSAinP1363Format");
        v.initVerify(kp.getPublic());
        v.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        byte[] sig = WebPushCrypto.unb64(parts[2]);
        assertThat(sig).hasSize(64);
        assertThat(v.verify(sig)).isTrue();
        assertThat(WebPushCrypto.rawPublic((java.security.interfaces.ECPublicKey) kp.getPublic())).hasSize(65);
        assertThat(Arrays.equals(WebPushCrypto.rawPublic(WebPushCrypto.publicFromRaw(
                WebPushCrypto.rawPublic((java.security.interfaces.ECPublicKey) kp.getPublic()))),
                WebPushCrypto.rawPublic((java.security.interfaces.ECPublicKey) kp.getPublic()))).isTrue();
    }
}
