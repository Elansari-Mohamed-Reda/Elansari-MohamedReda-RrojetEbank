package com.lumenbank.bot.web;

import com.lumenbank.bot.service.ConversationService;
import com.lumenbank.bot.service.ConversationService.BotTurn;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Local Telegram Sandbox and bot metadata used by the Angular demo page.
 * The sandbox speaks to the exact same ConversationService / MCP path as a real
 * Telegram chat; only the transport differs.
 */
@RestController
@RequestMapping("/api/bot")
public class BotSimulatorController {

    private final ConversationService conversationService;
    private final boolean pollingEnabled;
    private final String botUsername;

    public BotSimulatorController(ConversationService conversationService,
                                  @Value("${lumen.telegram.bot-token:}") String botToken,
                                  @Value("${lumen.telegram.bot-username:LumenEBankBot}") String botUsername) {
        this.conversationService = conversationService;
        this.pollingEnabled = botToken != null && !botToken.isBlank();
        this.botUsername = botUsername == null ? "LumenEBankBot" : botUsername.replaceFirst("^@", "");
    }

    public record SimulatorMessage(
            @NotBlank @Size(max = 80) String chatId,
            @NotBlank @Size(max = 1000) String text) {
    }

    public record SimulatorReply(
            String chatId,
            List<String> replies,
            String state,
            Instant repliedAt) {
    }

    @PostMapping("/simulator/messages")
    public SimulatorReply sendMessage(@Valid @RequestBody SimulatorMessage message) {
        BotTurn turn = conversationService.handle(message.chatId(), message.text());
        return new SimulatorReply(turn.chatId(), turn.replies(), turn.state(), Instant.now());
    }

    @GetMapping("/info")
    public Map<String, Object> info() {
        return Map.of(
                "service", "telegram-mcp-bot",
                "botUsername", botUsername,
                "mode", pollingEnabled ? "TELEGRAM_POLLING" : "SANDBOX",
                "telegramPollingEnabled", pollingEnabled,
                "sandboxEnabled", true,
                "transport", "MCP over Streamable HTTP -> credit-service /mcp",
                "commands", List.of("APPLY", "/link CODE", "/status REFERENCE", "CONFIRM", "CANCEL", "/help"));
    }
}
