package com.lumenbank.credit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "telegram_link_codes")
public class TelegramLinkCode {

    @Id
    @Column(length = 16)
    private String code;

    @Column(name = "client_id", nullable = false, length = 64)
    private String clientId;

    @Column(name = "client_username", nullable = false, length = 100)
    private String clientUsername;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(nullable = false)
    private boolean consumed;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected TelegramLinkCode() {
        // JPA
    }

    public TelegramLinkCode(String code, String clientId, String clientUsername, Instant expiresAt, Instant createdAt) {
        this.code = code;
        this.clientId = clientId;
        this.clientUsername = clientUsername;
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
        this.consumed = false;
    }

    public void consume() {
        this.consumed = true;
    }

    public String getCode() {
        return code;
    }

    public String getClientId() {
        return clientId;
    }

    public String getClientUsername() {
        return clientUsername;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public boolean isConsumed() {
        return consumed;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
