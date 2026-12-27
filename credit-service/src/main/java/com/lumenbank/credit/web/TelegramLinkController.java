package com.lumenbank.credit.web;

import com.lumenbank.credit.security.Actor;
import com.lumenbank.credit.service.TelegramLinkService;
import com.lumenbank.credit.web.dto.TelegramDtos;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/credit/telegram")
@PreAuthorize("hasAuthority('CLIENT')")
public class TelegramLinkController {

    private final TelegramLinkService telegramLinkService;

    public TelegramLinkController(TelegramLinkService telegramLinkService) {
        this.telegramLinkService = telegramLinkService;
    }

    @PostMapping("/link-codes")
    @ResponseStatus(HttpStatus.CREATED)
    public TelegramDtos.LinkCodeResponse createLinkCode(@AuthenticationPrincipal Jwt jwt,
                                                        Authentication authentication) {
        Actor actor = Actor.from(jwt, authentication);
        var view = telegramLinkService.createLinkCode(actor);
        return new TelegramDtos.LinkCodeResponse(
                view.code(), view.expiresAt(), view.botUsername(), view.deepLink(), view.ttlSeconds());
    }

    @GetMapping("/status")
    public TelegramDtos.LinkStatusResponse status(@AuthenticationPrincipal Jwt jwt,
                                                  Authentication authentication) {
        Actor actor = Actor.from(jwt, authentication);
        var view = telegramLinkService.statusForClient(actor.clientId());
        return new TelegramDtos.LinkStatusResponse(view.linked(), view.chatLabel(), view.linkedAt());
    }

    @DeleteMapping("/link")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unlink(@AuthenticationPrincipal Jwt jwt, Authentication authentication) {
        Actor actor = Actor.from(jwt, authentication);
        telegramLinkService.unlinkClient(actor.clientId());
    }
}
