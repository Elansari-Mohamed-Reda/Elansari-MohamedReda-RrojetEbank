package com.lumenbank.credit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

@Entity
@Table(name = "telegram_accounts",
        uniqueConstraints = @UniqueConstraint(name = "uk_telegram_client", columnNames = "client_id"))
public class TelegramAccount {

    @Id
    @Column(name = "chat_id", length = 128)
    private String chatId;

    @Column(name = "client_id", nullable = false, unique = true, length = 64)
    private String clientId;

    @Column(name = "client_username", nullable = false, length = 100)
    private String clientUsername;

    @Column(name = "linked_at", nullable = false)
    private Instant linkedAt;

    protected TelegramAccount() {
        // JPA
    }

    public TelegramAccount(String chatId, String clientId, String clientUsername, Instant linkedAt) {
        this.chatId = chatId;
        this.clientId = clientId;
        this.clientUsername = clientUsername;
        this.linkedAt = linkedAt;
    }

    public String getChatId() {
        return chatId;
    }

    public String getClientId() {
        return clientId;
    }

    public String getClientUsername() {
        return clientUsername;
    }

    public Instant getLinkedAt() {
        return linkedAt;
    }
}
