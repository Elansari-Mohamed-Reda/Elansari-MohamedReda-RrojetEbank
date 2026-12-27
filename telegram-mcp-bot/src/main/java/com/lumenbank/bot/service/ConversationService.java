package com.lumenbank.bot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.lumenbank.bot.mcp.McpClient;
import com.lumenbank.bot.mcp.McpException;
import com.lumenbank.bot.mcp.McpResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic conversation state machine shared by the real Telegram adapter and the
 * local Telegram Sandbox. It only calls submit_credit_request after an explicit CONFIRM;
 * abandoned or cancelled conversations never create a credit request.
 */
@Service
public class ConversationService {

    private static final Logger log = LoggerFactory.getLogger(ConversationService.class);

    private static final Pattern LINK_COMMAND =
            Pattern.compile("^/link(?:@\\w+)?\\s+(\\S+).*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern START_PAYLOAD =
            Pattern.compile("^/start(?:@\\w+)?\\s+(\\S+).*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern STATUS_COMMAND =
            Pattern.compile("^/status(?:@\\w+)?\\s+(\\S+).*$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> APPLY_PHRASES = Set.of(
            "apply", "new request", "/new", "new credit request", "credit request",
            "apply for credit", "apply for a credit", "credit", "loan", "start");

    private static final String UNAVAILABLE =
            "The E-Bank service is temporarily unavailable. Please try again in a moment.";
    private static final String UNLINKED_GUIDANCE =
            "This Telegram chat is not linked yet. Open Lumen E-Bank -> Telegram, generate a one-time code, "
                    + "then send /link CODE here (or use the Open Telegram button).";

    public enum State {
        IDLE, AWAITING_AMOUNT, AWAITING_DURATION, AWAITING_CONFIRMATION
    }

    public record BotTurn(String chatId, List<String> replies, String state) {
    }

    private static final class Conversation {
        State state = State.IDLE;
        BigDecimal amount;
        Integer durationMonths;
        String conversationId;
        Instant updatedAt;

        void touch(Clock clock) {
            this.updatedAt = clock.instant();
        }

        void reset(Clock clock) {
            this.state = State.IDLE;
            this.amount = null;
            this.durationMonths = null;
            this.conversationId = null;
            touch(clock);
        }
    }

    private final McpClient mcpClient;
    private final Clock clock;
    private final long conversationTimeoutMinutes;
    private final Map<String, Conversation> conversations = new ConcurrentHashMap<>();
    private final Map<String, Object> chatLocks = new ConcurrentHashMap<>();

    public ConversationService(McpClient mcpClient,
                               Clock clock,
                               @Value("${lumen.bot.conversation-timeout-minutes:15}") long conversationTimeoutMinutes) {
        this.mcpClient = mcpClient;
        this.clock = clock;
        this.conversationTimeoutMinutes = conversationTimeoutMinutes;
    }

    public BotTurn handle(String rawChatId, String rawText) {
        String chatId = normalizeChatId(rawChatId);
        String text = rawText == null ? "" : rawText.trim();
        Object lock = chatLocks.computeIfAbsent(chatId, key -> new Object());
        synchronized (lock) {
            Conversation conversation = conversations.computeIfAbsent(chatId, key -> new Conversation());
            conversation.touch(clock);
            List<String> replies = process(chatId, text, conversation);
            return new BotTurn(chatId, replies, conversation.state.name());
        }
    }

    @Scheduled(fixedDelayString = "${lumen.bot.cleanup-interval-ms:60000}")
    public void purgeExpiredConversations() {
        Instant cutoff = clock.instant().minus(Duration.ofMinutes(conversationTimeoutMinutes));
        int before = conversations.size();
        conversations.entrySet().removeIf(entry -> entry.getValue().updatedAt.isBefore(cutoff));
        int removed = before - conversations.size();
        if (removed > 0) {
            log.info("Expired {} idle Telegram conversations; no credit request was created by abandonment", removed);
        }
    }

    private List<String> process(String chatId, String text, Conversation conversation) {
        if (text.isBlank()) {
            return helpText();
        }
        String lower = text.toLowerCase(Locale.ROOT);

        if (lower.equals("/cancel") || lower.equals("cancel")) {
            conversation.reset(clock);
            return List.of("Conversation cancelled. No credit request was created.");
        }

        Matcher link = LINK_COMMAND.matcher(text);
        if (link.matches()) {
            conversation.reset(clock);
            return linkChat(chatId, link.group(1));
        }
        Matcher startPayload = START_PAYLOAD.matcher(text);
        if (startPayload.matches()) {
            conversation.reset(clock);
            return linkChat(chatId, startPayload.group(1));
        }
        if (lower.equals("/start") || lower.startsWith("/start@") || lower.equals("/start ")) {
            conversation.reset(clock);
            return welcome(chatId);
        }
        Matcher status = STATUS_COMMAND.matcher(text);
        if (status.matches()) {
            return requestStatus(chatId, status.group(1));
        }
        if (lower.equals("/status") || lower.equals("status")) {
            return List.of("Send /status REFERENCE, for example /status LB-CR-7K4M2Q.");
        }
        if (lower.equals("/help") || lower.equals("help")) {
            return helpText();
        }
        if (lower.equals("/apply")) {
            return beginApplication(chatId, conversation);
        }

        return switch (conversation.state) {
            case IDLE -> idle(chatId, text, conversation);
            case AWAITING_AMOUNT -> awaitAmount(text, conversation);
            case AWAITING_DURATION -> awaitDuration(text, conversation);
            case AWAITING_CONFIRMATION -> awaitConfirmation(chatId, text, conversation);
        };
    }

    private List<String> welcome(String chatId) {
        try {
            McpResult linked = mcpClient.callTool("get_linked_client", Map.of("chatId", chatId));
            if (!linked.error() && linked.structuredBoolean("linked")) {
                String username = safe(linked.structuredText("clientUsername"));
                return List.of("Welcome back, " + username + "! This chat is linked to your Lumen E-Bank identity.\n"
                        + "Send APPLY to submit a credit request, /status REFERENCE to track one, or /help for commands.");
            }
        } catch (McpException e) {
            log.warn("Could not check Telegram link on /start: {}", e.getMessage());
            return List.of("Welcome to Lumen E-Bank on Telegram.\n"
                    + "The linking service is temporarily unavailable. Please try /link CODE again shortly.");
        }
        return List.of("Welcome to Lumen E-Bank on Telegram.\n"
                + "To submit a credit request, link this chat first:\n"
                + "1. Open Lumen E-Bank -> Telegram and generate a one-time code.\n"
                + "2. Send /link CODE here.\n"
                + "Already linked? Send APPLY. Send /help for all commands.");
    }

    private List<String> helpText() {
        return List.of("Lumen E-Bank assistant - commands:\n"
                + "• APPLY - start a credit request (amount + duration)\n"
                + "• /link CODE - connect this chat with a one-time code from your E-Bank space\n"
                + "• /status REFERENCE - track a credit request\n"
                + "• CANCEL - discard the current conversation\n"
                + "• /start - show the welcome message\n"
                + "A request is only submitted after you reply CONFIRM to the summary.");
    }

    private List<String> linkChat(String chatId, String code) {
        try {
            McpResult result = mcpClient.callTool("link_telegram_account",
                    Map.of("code", code.trim(), "chatId", chatId));
            if (result.error()) {
                return List.of("I couldn't link this chat: " + cleanError(result.text())
                        + "\nGenerate a fresh code in Lumen E-Bank -> Telegram and send /link CODE again.");
            }
            String username = safe(result.structuredText("clientUsername"));
            if (result.structuredBoolean("alreadyLinked")) {
                return List.of("This chat is already linked to Lumen E-Bank client " + username
                        + ".\nSend APPLY to start a credit request.");
            }
            return List.of("✅ Linked! This Telegram chat is now connected to Lumen E-Bank client " + username
                    + ".\nSend APPLY to start a credit request.");
        } catch (McpException e) {
            log.warn("MCP unavailable while linking Telegram chat: {}", e.getMessage());
            return List.of(UNAVAILABLE);
        }
    }

    private List<String> idle(String chatId, String text, Conversation conversation) {
        if (isApplyIntent(text)) {
            return beginApplication(chatId, conversation);
        }
        return List.of("I can help you submit a credit request on Lumen E-Bank.\n"
                + "Send APPLY to start, /status REFERENCE to track a request, or /help for commands.");
    }

    private List<String> beginApplication(String chatId, Conversation conversation) {
        McpResult linked;
        try {
            linked = mcpClient.callTool("get_linked_client", Map.of("chatId", chatId));
        } catch (McpException e) {
            log.warn("MCP unavailable while starting Telegram application: {}", e.getMessage());
            return List.of(UNAVAILABLE);
        }
        if (linked.error()) {
            return List.of(UNAVAILABLE);
        }
        if (!linked.structuredBoolean("linked")) {
            conversation.reset(clock);
            return List.of(UNLINKED_GUIDANCE);
        }
        String username = safe(linked.structuredText("clientUsername"));
        conversation.reset(clock);
        conversation.state = State.AWAITING_AMOUNT;
        return List.of("Hi " + username + "! Let's prepare your credit request.\n"
                + "What amount would you like to finance? Enter an amount between MAD 1,000 and MAD 500,000 "
                + "(for example 25000). Send CANCEL to stop.");
    }

    private List<String> awaitAmount(String text, Conversation conversation) {
        BigDecimal amount = parseAmount(text);
        if (amount == null) {
            return List.of("That amount isn't valid. Enter an amount between MAD 1,000 and MAD 500,000 "
                    + "(for example 25000), or send CANCEL.");
        }
        conversation.amount = amount;
        conversation.state = State.AWAITING_DURATION;
        return List.of("Got it: MAD " + formatAmount(amount) + ".\n"
                + "Over how many months would you like to repay? Choose between 6 and 84 months "
                + "(for example 24 months). Send CANCEL to stop.");
    }

    private List<String> awaitDuration(String text, Conversation conversation) {
        Integer months = parseDurationMonths(text);
        if (months == null) {
            return List.of("That duration isn't valid. Enter a number of months between 6 and 84 "
                    + "(for example 24 months or 2 years), or send CANCEL.");
        }
        conversation.durationMonths = months;
        conversation.conversationId = UUID.randomUUID().toString();
        conversation.state = State.AWAITING_CONFIRMATION;
        BigDecimal monthly = LoanMath.estimatedMonthlyPayment(conversation.amount, months);
        return List.of("Here is your credit request summary:\n"
                + "• Amount: MAD " + formatAmount(conversation.amount) + "\n"
                + "• Duration: " + months + " months\n"
                + "• Indicative monthly payment: MAD " + formatAmount(monthly) + " (6.9% APR)\n\n"
                + "Reply CONFIRM to submit this request to Lumen E-Bank, or CANCEL to discard it. "
                + "Nothing is sent before you confirm.");
    }

    private List<String> awaitConfirmation(String chatId, String text, Conversation conversation) {
        if (!text.equalsIgnoreCase("CONFIRM")) {
            return List.of("Nothing has been sent yet. Please reply exactly CONFIRM to submit your request for MAD "
                    + formatAmount(conversation.amount) + " over " + conversation.durationMonths
                    + " months, or CANCEL to discard it.");
        }

        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("chatId", chatId);
        arguments.put("amount", conversation.amount);
        arguments.put("durationMonths", conversation.durationMonths);
        arguments.put("idempotencyKey", conversation.conversationId);

        McpResult result;
        try {
            result = mcpClient.callTool("submit_credit_request", arguments);
        } catch (McpException e) {
            log.warn("MCP submit unavailable, keeping confirmation open for safe retry: {}", e.getMessage());
            return List.of("The E-Bank service is temporarily unavailable. The request has not been confirmed yet.\n"
                    + "Reply CONFIRM to retry safely, or CANCEL to discard it.");
        }

        if (result.error()) {
            String error = cleanError(result.text());
            String lower = error.toLowerCase(Locale.ROOT);
            if (lower.contains("not linked")) {
                conversation.reset(clock);
                return List.of("I couldn't submit the request: " + error + "\n" + UNLINKED_GUIDANCE);
            }
            return List.of("I couldn't submit the request: " + error
                    + "\nYour request was not created. Reply CONFIRM to retry or CANCEL to discard it.");
        }

        String reference = safe(result.structuredText("reference"));
        String status = safe(result.structuredText("status"));
        String amount = formatAmount(conversation.amount);
        int months = conversation.durationMonths;
        conversation.reset(clock);
        return List.of("✅ Credit request submitted.\n"
                + "Reference: " + reference + "\n"
                + "Amount: MAD " + amount + " · Duration: " + months + " months\n"
                + "Status: " + status + " · Channel: TELEGRAM\n\n"
                + "Track it here with /status " + reference
                + ", or find it in your Lumen E-Bank space under My requests.");
    }

    private List<String> requestStatus(String chatId, String reference) {
        try {
            McpResult result = mcpClient.callTool("get_credit_request_status",
                    Map.of("chatId", chatId, "reference", reference.trim()));
            if (result.error()) {
                return List.of("I couldn't read that request: " + cleanError(result.text()));
            }
            JsonNode data = result.structured();
            if (data == null) {
                return List.of("I couldn't read that request status right now.");
            }
            String status = data.path("status").asText("UNKNOWN");
            String amount = data.hasNonNull("amount") ? formatAmount(data.get("amount").decimalValue()) : "-";
            String months = data.hasNonNull("durationMonths") ? data.get("durationMonths").asText() : "-";
            StringBuilder builder = new StringBuilder();
            builder.append("Reference: ").append(data.path("reference").asText()).append('\n');
            builder.append("Status: ").append(status).append('\n');
            builder.append("Amount: MAD ").append(amount).append(" · Duration: ").append(months).append(" months\n");
            builder.append("Deposited: ").append(formatInstant(data.path("depositedAt").asText(null))).append('\n');
            if ("PENDING".equals(status)) {
                builder.append("Decision: awaiting advisor review.");
            } else {
                builder.append("Decision: ").append(status);
                if (data.hasNonNull("decidedBy")) {
                    builder.append(" by ").append(data.get("decidedBy").asText());
                }
                if (data.hasNonNull("decidedAt")) {
                    builder.append(" on ").append(formatInstant(data.get("decidedAt").asText()));
                }
                if (data.hasNonNull("decisionReason")) {
                    builder.append("\nReason: ").append(data.get("decisionReason").asText());
                }
            }
            return List.of(builder.toString());
        } catch (McpException e) {
            log.warn("MCP unavailable while reading status: {}", e.getMessage());
            return List.of(UNAVAILABLE);
        }
    }

    static BigDecimal parseAmount(String rawText) {
        if (rawText == null) {
            return null;
        }
        String cleaned = rawText.trim().toUpperCase(Locale.ROOT)
                .replaceAll("\\b(MAD|DHS|DH)\\b", "")
                .trim();
        boolean kilo = cleaned.endsWith("K");
        if (kilo) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        cleaned = cleaned.replace(" ", "").replace("_", "").replace(",", "");
        if (!cleaned.matches("\\d+(\\.\\d{1,2})?")) {
            return null;
        }
        try {
            BigDecimal value = new BigDecimal(cleaned);
            if (kilo) {
                value = value.multiply(BigDecimal.valueOf(1000));
            }
            if (value.compareTo(new BigDecimal("1000")) < 0 || value.compareTo(new BigDecimal("500000")) > 0) {
                return null;
            }
            return value.setScale(2, RoundingMode.HALF_UP);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Integer parseDurationMonths(String rawText) {
        if (rawText == null) {
            return null;
        }
        String normalized = rawText.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        Matcher matcher = Pattern.compile("^(\\d{1,3})\\s*(mo|mos|month|months|m|ans?|an|years?|y)?$")
                .matcher(normalized);
        if (!matcher.matches()) {
            return null;
        }
        int value = Integer.parseInt(matcher.group(1));
        String unit = matcher.group(2);
        if (unit != null && (unit.equals("y") || unit.equals("year") || unit.equals("years")
                || unit.equals("an") || unit.equals("ans"))) {
            value *= 12;
        }
        if (value < 6 || value > 84) {
            return null;
        }
        return value;
    }

    private boolean isApplyIntent(String text) {
        String lower = text.trim().toLowerCase(Locale.ROOT);
        return APPLY_PHRASES.contains(lower)
                || lower.startsWith("apply for")
                || (lower.contains("credit request") && lower.length() < 40);
    }

    private String normalizeChatId(String rawChatId) {
        if (rawChatId == null || rawChatId.isBlank()) {
            throw new IllegalArgumentException("chatId is required.");
        }
        String chatId = rawChatId.trim();
        if (chatId.length() > 80) {
            throw new IllegalArgumentException("chatId must not exceed 80 characters.");
        }
        return chatId;
    }

    private static String formatAmount(BigDecimal amount) {
        return String.format(Locale.US, "%,.2f", amount.setScale(2, RoundingMode.HALF_UP));
    }

    private static String formatInstant(String iso) {
        if (iso == null || iso.isBlank()) {
            return "-";
        }
        try {
            return Instant.parse(iso).toString().replace("T", " ").replace("Z", " UTC");
        } catch (Exception e) {
            return iso;
        }
    }

    private static String cleanError(String message) {
        if (message == null || message.isBlank()) {
            return "the credit service returned an error";
        }
        return message.length() > 280 ? message.substring(0, 277) + "..." : message;
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "client" : value;
    }
}
