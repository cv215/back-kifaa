package com.kifaa.ledger.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

/**
 * Compte du grand livre. Ne contient AUCUN solde : le solde est toujours calculé à partir des écritures.
 * La colonne version sert uniquement au verrouillage lors des mouvements.
 */
@Entity
@Table(name = "ledger_accounts")
public class LedgerAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private String code;

    @Column(name = "owner_user_id", updatable = false)
    private Long ownerUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_kind", nullable = false, updatable = false)
    private AccountKind accountKind;

    @Column(name = "normal_side", nullable = false, updatable = false)
    private String normalSide;

    @Column(nullable = false, updatable = false)
    private String currency;

    @Column(nullable = false, updatable = false)
    private String environment;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Version
    private long version;

    protected LedgerAccount() {
    }

    public LedgerAccount(String code, Long ownerUserId, AccountKind kind, String environment, Instant now) {
        this.code = code;
        this.ownerUserId = ownerUserId;
        this.accountKind = kind;
        this.normalSide = kind.normalSide().name();
        this.currency = "XAF";
        this.environment = environment;
        this.createdAt = now;
    }

    public static String userCode(Long userId, AccountKind kind, String env) {
        return "U" + userId + ":" + kind.name() + ":" + env;
    }

    public static String systemCode(AccountKind kind, String qualifier, String env) {
        return kind.name() + (qualifier == null ? "" : ":" + qualifier) + ":" + env;
    }

    public Long getId() { return id; }
    public String getCode() { return code; }
    public Long getOwnerUserId() { return ownerUserId; }
    public AccountKind getAccountKind() { return accountKind; }
    public String getEnvironment() { return environment; }
}
