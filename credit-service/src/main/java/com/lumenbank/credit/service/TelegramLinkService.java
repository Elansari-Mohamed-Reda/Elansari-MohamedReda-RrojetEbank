package com.lumenbank.credit.service;

import com.lumenbank.credit.domain.TelegramAccount;
import com.lumenbank.credit.domain.TelegramLinkCode;
import com.lumenbank.credit.repository.TelegramAccountRepository;
import com.lumenbank.credit.repository.TelegramLinkCodeRepository;
import com.lumenbank.credit.security.Actor;
import com.lumenbank.credit.service.exception.McpToolException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

@Service
public class TelegramLinkService {

    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private final SecureRandom secureRandom = new SecureRandom();

    private final TelegramLinkCodeRepository codes;
    private final TelegramAccountRepository accounts;
    private final Clock clock;
    private final String botUsername;
    private final int ttlSeconds;

    public TelegramLinkService(TelegramLinkCodeRepository codes,
                               TelegramAccountRepository accounts,
                               Clock clock,
                               @Value("${lumen.telegram.bot-username:LumenEBankBot}") String botUsername,
                               @Value("${lumen.telegram.link-code-ttl-seconds:600}") int ttlSeconds) {
        this.codes = codes;
        this.accounts = accounts;
        this.clock = clock;
        this.botUsername = botUsername == null ? "LumenEBankBot" : botUsername.replaceFirst("^@", "");
        this.ttlSeconds = ttlSeconds;
    }

    public record LinkCodeView(String code, Instant expiresAt, String botUsername, String deepLink, int ttlSeconds) {
    }

    public record LinkStatusView(boolean linked, String chatLabel, Instant linkedAt) {
    }

    public record LinkedAccountView(String chatId, String clientId, String clientUsername, Instant linkedAt) {
    }

    public record LinkAccountOutcome(boolean linked, String clientUsername, String chatLabel,
                                     Instant linkedAt, boolean alreadyLinked) {
    }

    @Transactional
    public LinkCodeView createLinkCode(Actor client) {
        Instant now = clock.instant();
        codes.revokeActiveCodes(client.clientId());
        String code = generateUniqueCode();
        Instant expiresAt = now.plusSeconds(ttlSeconds);
        codes.saveAndFlush(new TelegramLinkCode(code, client.clientId(), client.username(), expiresAt, now));
        String deepLink = "https://t.me/" + botUsername + "?start=" + code;
        return new LinkCodeView(code, expiresAt, botUsername, deepLink, ttlSeconds);
    }

    @Transactional(readOnly = true)
    public LinkStatusView statusForClient(String clientId) {
        return accounts.findByClientId(clientId)
                .map(account -> new LinkStatusView(true, chatLabel(account.getChatId()), account.getLinkedAt()))
                .orElseGet(() -> new LinkStatusView(false, null, null));
    }

    @Transactional
    public void unlinkClient(String clientId) {
        accounts.findByClientId(clientId).ifPresent(accounts::delete);
    }

    @Transactional
    public LinkAccountOutcome linkAccount(String rawCode, String rawChatId) {
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT);
        String chatId = normalizeChatId(rawChatId);
        if (code.isBlank()) {
            throw new McpToolException("A link code is required. Generate one in your Lumen E-Bank space first.");
        }
        Instant now = clock.instant();
        TelegramLinkCode linkCode = codes.findById(code)
                .orElseThrow(() -> new McpToolException(
                        "This link code is invalid. Generate a fresh code in your Lumen E-Bank space."));
        if (linkCode.isConsumed()) {
            throw new McpToolException("This link code has already been used. Generate a fresh code in your Lumen E-Bank space.");
        }
        if (linkCode.getExpiresAt().isBefore(now)) {
            linkCode.consume();
            codes.save(linkCode);
            throw new McpToolException("This link code has expired. Generate a fresh code in your Lumen E-Bank space.");
        }

        Optional<TelegramAccount> byChat = accounts.findById(chatId);
        if (byChat.isPresent() && !byChat.get().getClientId().equals(linkCode.getClientId())) {
            throw new McpToolException("This Telegram chat is already linked to a different E-Bank client.");
        }

        Optional<TelegramAccount> byClient = accounts.findByClientId(linkCode.getClientId());
        boolean alreadyLinked = byChat.isPresent();
        if (byClient.isPresent() && !byClient.get().getChatId().equals(chatId)) {
            accounts.delete(byClient.get());
            accounts.flush();
        }

        TelegramAccount account;
        if (alreadyLinked) {
            account = byChat.get();
        } else {
            account = accounts.saveAndFlush(new TelegramAccount(
                    chatId, linkCode.getClientId(), linkCode.getClientUsername(), now));
        }
        linkCode.consume();
        codes.save(linkCode);
        return new LinkAccountOutcome(true, account.getClientUsername(), chatLabel(chatId),
                account.getLinkedAt(), alreadyLinked);
    }

    @Transactional(readOnly = true)
    public LinkedAccountView requireLinkedAccount(String rawChatId) {
        String chatId = normalizeChatId(rawChatId);
        return accounts.findById(chatId)
                .map(account -> new LinkedAccountView(account.getChatId(), account.getClientId(),
                        account.getClientUsername(), account.getLinkedAt()))
                .orElseThrow(() -> new McpToolException(
                        "This Telegram chat is not linked to an E-Bank client yet. Generate a link code in your Lumen E-Bank space, then send /link CODE."));
    }

    @Transactional(readOnly = true)
    public Optional<LinkedAccountView> findLinkedAccount(String rawChatId) {
        if (rawChatId == null || rawChatId.isBlank()) {
            return Optional.empty();
        }
        return accounts.findById(rawChatId.trim())
                .map(account -> new LinkedAccountView(account.getChatId(), account.getClientId(),
                        account.getClientUsername(), account.getLinkedAt()));
    }

    private String normalizeChatId(String rawChatId) {
        if (rawChatId == null || rawChatId.isBlank()) {
            throw new McpToolException("A Telegram chat id is required.");
        }
        String chatId = rawChatId.trim();
        if (chatId.length() > 128) {
            throw new McpToolException("The Telegram chat id is too long.");
        }
        return chatId;
    }

    private String generateUniqueCode() {
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder builder = new StringBuilder(8);
            for (int i = 0; i < 8; i++) {
                builder.append(CODE_ALPHABET.charAt(secureRandom.nextInt(CODE_ALPHABET.length())));
            }
            String code = builder.toString();
            if (!codes.existsById(code)) {
                return code;
            }
        }
        throw new IllegalStateException("Could not allocate a unique link code.");
    }

    public static String chatLabel(String chatId) {
        if (chatId == null) {
            return null;
        }
        if (chatId.startsWith("sandbox")) {
            return "Telegram Sandbox";
        }
        if (chatId.length() <= 4) {
            return "Telegram chat";
        }
        return "•••• " + chatId.substring(chatId.length() - 4);
    }
}
