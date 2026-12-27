package com.lumenbank.credit.mcp;

import com.lumenbank.credit.domain.CreditChannel;
import com.lumenbank.credit.domain.CreditRequest;
import com.lumenbank.credit.service.CreditRequestService;
import com.lumenbank.credit.service.TelegramLinkService;
import com.lumenbank.credit.service.TelegramLinkService.LinkAccountOutcome;
import com.lumenbank.credit.service.TelegramLinkService.LinkedAccountView;
import com.lumenbank.credit.service.exception.McpToolException;
import com.lumenbank.credit.service.exception.NotFoundException;
import com.lumenbank.credit.web.dto.CreateCreditRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Business implementation of the MCP tools exposed by the credit microservice.
 * Every tool resolves the caller's identity inside the credit domain; the bot never
 * supplies a client id or role directly.
 */
@Service
public class McpToolService {

    private final TelegramLinkService telegramLinkService;
    private final CreditRequestService creditRequestService;

    public McpToolService(TelegramLinkService telegramLinkService,
                          CreditRequestService creditRequestService) {
        this.telegramLinkService = telegramLinkService;
        this.creditRequestService = creditRequestService;
    }

    public record LinkToolResult(boolean linked, String clientUsername, String chatLabel,
                                 Instant linkedAt, boolean alreadyLinked) {
    }

    public record SubmitToolResult(String reference, String status, BigDecimal amount,
                                   Integer durationMonths, String channel, String clientUsername,
                                   Instant depositedAt, boolean idempotentReplay) {
    }

    public record StatusToolResult(String reference, String status, BigDecimal amount,
                                   Integer durationMonths, String channel, String clientUsername,
                                   Instant depositedAt, Instant decidedAt, String decidedBy,
                                   String decisionReason) {
    }

    public record LinkedClientResult(boolean linked, String clientUsername, String chatLabel, Instant linkedAt) {
    }

    public LinkToolResult linkTelegramAccount(String code, String chatId) {
        LinkAccountOutcome outcome = telegramLinkService.linkAccount(code, chatId);
        return new LinkToolResult(outcome.linked(), outcome.clientUsername(), outcome.chatLabel(),
                outcome.linkedAt(), outcome.alreadyLinked());
    }

    public LinkedClientResult getLinkedClient(String chatId) {
        return telegramLinkService.findLinkedAccount(chatId)
                .map(link -> new LinkedClientResult(true, link.clientUsername(),
                        TelegramLinkService.chatLabel(link.chatId()), link.linkedAt()))
                .orElseGet(() -> new LinkedClientResult(false, null, null, null));
    }

    public SubmitToolResult submitCreditRequest(String chatId, BigDecimal amount, Integer durationMonths,
                                                String idempotencyKey) {
        LinkedAccountView link = telegramLinkService.requireLinkedAccount(chatId);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new McpToolException("idempotencyKey is required so that retries cannot duplicate a request.");
        }
        if (idempotencyKey.length() > 160) {
            throw new McpToolException("idempotencyKey is too long.");
        }
        String stableKey = "telegram:" + sha256(link.chatId() + ":" + idempotencyKey.trim());

        var outcome = creditRequestService.createFromChannel(
                link.clientId(),
                link.clientUsername(),
                new CreateCreditRequest(amount, durationMonths),
                CreditChannel.TELEGRAM,
                stableKey);
        CreditRequest request = outcome.request();
        return new SubmitToolResult(
                request.getReference(),
                request.getStatus().name(),
                request.getAmount(),
                request.getDurationMonths(),
                request.getChannel().name(),
                request.getClientUsername(),
                request.getCreatedAt(),
                outcome.idempotentReplay());
    }

    public StatusToolResult getCreditRequestStatus(String chatId, String reference) {
        LinkedAccountView link = telegramLinkService.requireLinkedAccount(chatId);
        if (reference == null || reference.isBlank()) {
            throw new McpToolException("A credit request reference is required.");
        }
        CreditRequest request;
        try {
            request = creditRequestService.findByReference(reference);
        } catch (NotFoundException e) {
            throw new McpToolException("No credit request was found for reference " + reference.trim() + ".");
        }
        if (!request.getClientId().equals(link.clientId())) {
            throw new McpToolException("That reference does not belong to the client linked to this Telegram chat.");
        }
        return new StatusToolResult(
                request.getReference(),
                request.getStatus().name(),
                request.getAmount(),
                request.getDurationMonths(),
                request.getChannel().name(),
                request.getClientUsername(),
                request.getCreatedAt(),
                request.getDecidedAt(),
                request.getDecidedBy(),
                request.getDecisionReason());
    }

    private String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
