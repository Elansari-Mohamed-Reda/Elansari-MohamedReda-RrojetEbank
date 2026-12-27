package com.lumenbank.credit.web;

import com.lumenbank.credit.domain.CreditChannel;
import com.lumenbank.credit.domain.CreditRequest;
import com.lumenbank.credit.domain.CreditStatus;
import com.lumenbank.credit.security.Actor;
import com.lumenbank.credit.service.CreditRequestService;
import com.lumenbank.credit.web.dto.CreateCreditRequest;
import com.lumenbank.credit.web.dto.CreditRequestResponse;
import com.lumenbank.credit.web.dto.DecisionRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/credit")
public class CreditRequestController {

    private final CreditRequestService creditRequestService;

    public CreditRequestController(CreditRequestService creditRequestService) {
        this.creditRequestService = creditRequestService;
    }

    @PostMapping("/requests")
    @PreAuthorize("hasAuthority('CLIENT')")
    public ResponseEntity<CreditRequestResponse> createRequest(
            @Valid @RequestBody CreateCreditRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal Jwt jwt,
            Authentication authentication) {
        Actor actor = Actor.from(jwt, authentication);
        var outcome = creditRequestService.createWebRequest(actor, request, idempotencyKey);
        HttpStatus status = outcome.idempotentReplay() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(CreditRequestResponse.from(outcome.request()));
    }

    @GetMapping("/requests")
    @PreAuthorize("hasAnyAuthority('CLIENT', 'ADVISOR')")
    public List<CreditRequestResponse> listRequests(
            @RequestParam(required = false) CreditStatus status,
            @RequestParam(required = false) CreditChannel channel,
            @AuthenticationPrincipal Jwt jwt,
            Authentication authentication) {
        Actor actor = Actor.from(jwt, authentication);
        return creditRequestService.listForActor(actor, status, channel).stream()
                .map(CreditRequestResponse::from)
                .toList();
    }

    @GetMapping("/requests/{reference}")
    @PreAuthorize("hasAnyAuthority('CLIENT', 'ADVISOR')")
    public CreditRequestResponse getRequest(@PathVariable String reference,
                                            @AuthenticationPrincipal Jwt jwt,
                                            Authentication authentication) {
        Actor actor = Actor.from(jwt, authentication);
        CreditRequest request = creditRequestService.getForActor(reference, actor);
        return CreditRequestResponse.from(request);
    }

    @PostMapping("/requests/{reference}/decision")
    @PreAuthorize("hasAuthority('ADVISOR')")
    public CreditRequestResponse decide(@PathVariable String reference,
                                        @Valid @RequestBody DecisionRequest request,
                                        @AuthenticationPrincipal Jwt jwt,
                                        Authentication authentication) {
        Actor actor = Actor.from(jwt, authentication);
        CreditRequest decided = creditRequestService.decide(
                reference, actor.username(), request.decision(), request.reason());
        return CreditRequestResponse.from(decided);
    }
}
