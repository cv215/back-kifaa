package com.kifaa.delivery.arrival;

import com.kifaa.shared.crypto.Hashing;

/**
 * Signature des échanges entre les serveurs KIFAA et MyWakaCM (aucun navigateur ne connaît le secret).
 * <pre>
 *   X-Kifaa-Timestamp : secondes depuis 1970 (écart toléré : 5 minutes)
 *   X-Kifaa-Signature : hex(HMAC-SHA256(secret, timestamp + "\n" + METHODE + "\n" + chemin + "\n" + sha256hex(corps)))
 * </pre>
 * Le même calcul est fait des deux côtés (cf. KifaaClient dans MyWakaCM).
 */
public final class WakacmSignature {

    public static final String TIMESTAMP_HEADER = "X-Kifaa-Timestamp";
    public static final String SIGNATURE_HEADER = "X-Kifaa-Signature";
    static final long MAX_SKEW_SECONDS = 300;

    private WakacmSignature() {
    }

    public static String sign(String secret, long timestamp, String method, String path, byte[] body) {
        String payload = timestamp + "\n" + method.toUpperCase() + "\n" + path + "\n" + Hashing.sha256Hex(body == null ? new byte[0] : body);
        return Hashing.hmacSha256Hex(secret, payload);
    }

    public static boolean verify(String secret, String timestampHeader, String signatureHeader, String method, String path,
                                 byte[] body, long nowSeconds) {
        if (secret == null || timestampHeader == null || signatureHeader == null) {
            return false;
        }
        long ts;
        try {
            ts = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        if (Math.abs(nowSeconds - ts) > MAX_SKEW_SECONDS) {
            return false;
        }
        return Hashing.constantTimeEquals(sign(secret, ts, method, path, body), signatureHeader.trim().toLowerCase());
    }
}
