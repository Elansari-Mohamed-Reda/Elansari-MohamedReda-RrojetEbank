package com.lumenbank.bot.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lumenbank.bot.mcp.McpClient;
import com.lumenbank.bot.mcp.McpResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConversationServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-27T10:00:00Z"), ZoneOffset.UTC);

    private McpClient mcpClient;
    private ConversationService service;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        mcpClient = mock(McpClient.class);
        service = new ConversationService(mcpClient, CLOCK, 15);
        when(mcpClient.callTool(eq("get_linked_client"), anyMap())).thenReturn(
                new McpResult(false, "{}", objectMapper.valueToTree(Map.of(
                        "linked", true, "clientUsername", "amina.client"))));
    }

    @Test
    void abandonedConversationBeforeConfirmationNeverSubmitsARequest() {
        ConversationService.BotTurn start = service.handle("sandbox-abandon", "APPLY");
        assertThat(start.state()).isEqualTo("AWAITING_AMOUNT");
        assertThat(start.replies().get(0)).contains("What amount");

        ConversationService.BotTurn amount = service.handle("sandbox-abandon", "25 000 MAD");
        assertThat(amount.state()).isEqualTo("AWAITING_DURATION");

        ConversationService.BotTurn summary = service.handle("sandbox-abandon", "24 months");
        assertThat(summary.state()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(summary.replies().get(0))
                .contains("MAD 25,000.00")
                .contains("24 months")
                .contains("CONFIRM")
                .contains("Nothing is sent before you confirm");

        // The user walks away (or never confirms). No submit tool call was made.
        verify(mcpClient, never()).callTool(eq("submit_credit_request"), anyMap());
        assertThat(service.handle("sandbox-abandon", "hello?").state()).isEqualTo("AWAITING_CONFIRMATION");
        verify(mcpClient, never()).callTool(eq("submit_credit_request"), anyMap());

        // A non-explicit message is not treated as a confirmation.
        assertThat(service.handle("sandbox-abandon", "maybe later").state()).isEqualTo("AWAITING_CONFIRMATION");
        verify(mcpClient, never()).callTool(eq("submit_credit_request"), anyMap());

        // CANCEL discards the draft and returns to idle without submitting.
        ConversationService.BotTurn cancelled = service.handle("sandbox-abandon", "CANCEL");
        assertThat(cancelled.state()).isEqualTo("IDLE");
        assertThat(cancelled.replies().get(0)).contains("No credit request was created");
        verify(mcpClient, never()).callTool(eq("submit_credit_request"), anyMap());
    }

    @Test
    void confirmationSummaryIsFollowedByExactlyOneMcpSubmission() {
        when(mcpClient.callTool(eq("submit_credit_request"), anyMap())).thenReturn(
                new McpResult(false, "{}", objectMapper.valueToTree(Map.of(
                        "reference", "LB-CR-ABC234",
                        "status", "PENDING",
                        "amount", new BigDecimal("25000.00"),
                        "durationMonths", 24,
                        "channel", "TELEGRAM",
                        "clientUsername", "amina.client",
                        "idempotentReplay", false))));

        service.handle("sandbox-confirm", "apply for credit");
        service.handle("sandbox-confirm", "25k");
        service.handle("sandbox-confirm", "2 years");
        assertThat(service.handle("sandbox-confirm", "wait").state()).isEqualTo("AWAITING_CONFIRMATION");

        ConversationService.BotTurn submitted = service.handle("sandbox-confirm", "confirm");
        assertThat(submitted.state()).isEqualTo("IDLE");
        assertThat(submitted.replies().get(0))
                .contains("Reference: LB-CR-ABC234")
                .contains("Status: PENDING")
                .contains("Channel: TELEGRAM");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> arguments = ArgumentCaptor.forClass(Map.class);
        verify(mcpClient).callTool(eq("submit_credit_request"), arguments.capture());
        Map<String, Object> sent = arguments.getValue();
        assertThat(sent.get("chatId")).isEqualTo("sandbox-confirm");
        assertThat((BigDecimal) sent.get("amount")).isEqualByComparingTo("25000.00");
        assertThat(sent.get("durationMonths")).isEqualTo(24);
        assertThat(sent.get("idempotencyKey").toString()).isNotBlank();
    }

    @Test
    void unlinkedChatIsGuidedToLinkAndCannotStartApplication() {
        when(mcpClient.callTool(eq("get_linked_client"), anyMap())).thenReturn(
                new McpResult(false, "{}", objectMapper.valueToTree(Map.of("linked", false))));

        ConversationService.BotTurn turn = service.handle("sandbox-unlinked", "APPLY");
        assertThat(turn.state()).isEqualTo("IDLE");
        assertThat(turn.replies().get(0)).contains("/link");
        verify(mcpClient, never()).callTool(eq("submit_credit_request"), anyMap());
    }

    @Test
    void invalidAmountAndDurationKeepTheConversationOnTheSameStep() {
        service.handle("sandbox-validation", "APPLY");
        ConversationService.BotTurn badAmount = service.handle("sandbox-validation", "500");
        assertThat(badAmount.state()).isEqualTo("AWAITING_AMOUNT");
        assertThat(badAmount.replies().get(0)).contains("isn't valid");

        assertThat(service.handle("sandbox-validation", "10000").state()).isEqualTo("AWAITING_DURATION");
        ConversationService.BotTurn badDuration = service.handle("sandbox-validation", "120 months");
        assertThat(badDuration.state()).isEqualTo("AWAITING_DURATION");
        assertThat(badDuration.replies().get(0)).contains("isn't valid");
        verify(mcpClient, never()).callTool(eq("submit_credit_request"), anyMap());
    }

    @Test
    void linkCommandCallsTheMcpLinkTool() {
        when(mcpClient.callTool(eq("link_telegram_account"), anyMap())).thenReturn(
                new McpResult(false, "{}", objectMapper.valueToTree(Map.of(
                        "linked", true,
                        "clientUsername", "amina.client",
                        "chatLabel", "Telegram Sandbox",
                        "alreadyLinked", false))));

        ConversationService.BotTurn linked = service.handle("sandbox-link", "/link abcd2345");
        assertThat(linked.state()).isEqualTo("IDLE");
        assertThat(linked.replies().get(0)).contains("amina.client");
        verify(mcpClient).callTool(eq("link_telegram_account"), eq(Map.of("code", "abcd2345", "chatId", "sandbox-link")));
    }

    @Test
    void parsersAcceptFriendlyFormatsAndRejectOutOfRangeValues() {
        assertThat(ConversationService.parseAmount("25 000 MAD")).isEqualByComparingTo("25000.00");
        assertThat(ConversationService.parseAmount("25k")).isEqualByComparingTo("25000.00");
        assertThat(ConversationService.parseAmount("1,000 dh")).isEqualByComparingTo("1000.00");
        assertThat(ConversationService.parseAmount("500")).isNull();
        assertThat(ConversationService.parseAmount("600000")).isNull();
        assertThat(ConversationService.parseAmount("abc")).isNull();

        assertThat(ConversationService.parseDurationMonths("24")).isEqualTo(24);
        assertThat(ConversationService.parseDurationMonths("24 months")).isEqualTo(24);
        assertThat(ConversationService.parseDurationMonths("2 years")).isEqualTo(24);
        assertThat(ConversationService.parseDurationMonths("5")).isNull();
        assertThat(ConversationService.parseDurationMonths("85 months")).isNull();
        assertThat(ConversationService.parseDurationMonths("forever")).isNull();
    }
}
