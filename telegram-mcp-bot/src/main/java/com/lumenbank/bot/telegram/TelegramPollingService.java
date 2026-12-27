package com.lumenbank.bot.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.lumenbank.bot.service.ConversationService;
import com.lumenbank.bot.service.ConversationService.BotTurn;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Long-polling adapter for the real Telegram Bot API. It is dormant while
 * TELEGRAM_BOT_TOKEN is empty; the sandbox controller remains available in both modes.
 * The token is never logged.
 */
@Component
public class TelegramPollingService {

    private static final Logger log = LoggerFactory.getLogger(TelegramPollingService.class);

    private final ConversationService conversationService;
    private final RestClient restClient;
    private final String botToken;
    private final String apiBaseUrl;
    private final AtomicLong offset = new AtomicLong(0);
    private volatile boolean failureLogged;

    public TelegramPollingService(RestClient.Builder builder,
                                  ConversationService conversationService,
                                  @Value("${lumen.telegram.bot-token:}") String botToken,
                                  @Value("${lumen.telegram.api-base-url:https://api.telegram.org}") String apiBaseUrl) {
        this.restClient = builder.build();
        this.conversationService = conversationService;
        this.botToken = botToken == null ? "" : botToken.trim();
        this.apiBaseUrl = apiBaseUrl == null ? "https://api.telegram.org" : apiBaseUrl.replaceAll("/+$", "");
    }

    public boolean isEnabled() {
        return !botToken.isBlank();
    }

    @Scheduled(fixedDelayString = "${lumen.telegram.poll-interval-ms:2500}")
    public void poll() {
        if (!isEnabled()) {
            return;
        }
        try {
            JsonNode response = restClient.get()
                    .uri(apiBaseUrl + "/bot" + botToken + "/getUpdates?offset={offset}&timeout=0",
                            offset.get())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(JsonNode.class);
            if (failureLogged) {
                log.info("Telegram polling recovered.");
                failureLogged = false;
            }
            if (response == null || !response.path("ok").asBoolean(false)) {
                return;
            }
            for (JsonNode update : response.path("result")) {
                processUpdate(update);
            }
        } catch (RestClientResponseException e) {
            // Never log the request URL: it embeds the bot token.
            if (!failureLogged) {
                log.warn("Telegram polling rejected with HTTP {}. Check TELEGRAM_BOT_TOKEN.", e.getStatusCode().value());
                failureLogged = true;
            }
        } catch (Exception e) {
            if (!failureLogged) {
                log.warn("Telegram polling failed ({}). Retrying quietly.", e.getClass().getSimpleName());
                failureLogged = true;
            }
        }
    }

    private void processUpdate(JsonNode update) {
        long updateId = update.path("update_id").asLong();
        JsonNode message = update.path("message");
        String text = message.path("text").asText(null);
        String chatId = message.path("chat").path("id").asText(null);
        if (text != null && chatId != null && !text.isBlank()) {
            BotTurn turn = conversationService.handle(chatId, text);
            for (String reply : turn.replies()) {
                sendMessage(chatId, reply);
            }
        }
        offset.set(Math.max(offset.get(), updateId + 1));
    }

    private void sendMessage(String chatId, String text) {
        try {
            restClient.post()
                    .uri(apiBaseUrl + "/bot" + botToken + "/sendMessage")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(Map.of("chat_id", chatId, "text", truncate(text, 4000)))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            log.warn("Telegram sendMessage rejected with HTTP {}", e.getStatusCode().value());
        } catch (Exception e) {
            log.warn("Telegram sendMessage failed ({})", e.getClass().getSimpleName());
        }
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}
