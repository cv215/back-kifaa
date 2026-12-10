package com.kifaa.notification.push;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "web_push_keys")
public class WebPushKey {

    @Id
    private Integer id;

    @Column(name = "public_key", nullable = false)
    private String publicKey;

    @Column(name = "private_key_enc", nullable = false)
    private String privateKeyEnc;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected WebPushKey() {
    }

    public WebPushKey(String publicKey, String privateKeyEnc, Instant now) {
        this.id = 1;
        this.publicKey = publicKey;
        this.privateKeyEnc = privateKeyEnc;
        this.createdAt = now;
    }

    public String getPublicKey() { return publicKey; }
    public String getPrivateKeyEnc() { return privateKeyEnc; }
}
