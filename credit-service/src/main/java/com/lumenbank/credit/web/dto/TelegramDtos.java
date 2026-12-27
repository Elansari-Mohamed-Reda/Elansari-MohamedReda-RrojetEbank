package com.lumenbank.credit.web.dto;

import java.time.Instant;

public final class TelegramDtos {

    private TelegramDtos() {
    }

    public record LinkCodeResponse(
            String code,
            Instant expiresAt,
            String botUsername,
            String deepLink,
            int ttlSeconds) {
    }

    public record LinkStatusResponse(
            boolean linked,
            String chatLabel,
            Instant linkedAt) {
    }
}
