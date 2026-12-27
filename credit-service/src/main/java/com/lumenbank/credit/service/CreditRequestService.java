package com.lumenbank.credit.service;

import com.lumenbank.credit.domain.CreditChannel;
import com.lumenbank.credit.domain.CreditRequest;
import com.lumenbank.credit.domain.CreditStatus;
import com.lumenbank.credit.domain.Decision;
import com.lumenbank.credit.event.CreditEvent;
import com.lumenbank.credit.event.CreditEventPublisher;
import com.lumenbank.credit.repository.CreditRequestRepository;
import com.lumenbank.credit.security.Actor;
import com.lumenbank.credit.service.exception.BadRequestException;
import com.lumenbank.credit.service.exception.ConflictException;
import com.lumenbank.credit.service.exception.NotFoundException;
import com.lumenbank.credit.web.dto.CreateCreditRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class CreditRequestService {

    public static final BigDecimal MIN_AMOUNT = new BigDecimal("1000");
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("500000");
    public static final int MIN_DURATION_MONTHS = 6;
    public static final int MAX_DURATION_MONTHS = 84;

    private static final String REFERENCE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private final SecureRandom secureRandom = new SecureRandom();

    private final CreditRequestRepository requests;
    private final CreditEventPublisher eventPublisher;
    private final Clock clock;

    public CreditRequestService(CreditRequestRepository requests,
                                CreditEventPublisher eventPublisher,
                                Clock clock) {
        this.requests = requests;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    public record CreationOutcome(CreditRequest request, boolean idempotentReplay) {
    }

    @Transactional
    public CreationOutcome createWebRequest(Actor actor, CreateCreditRequest command, String idempotencyHeader) {
        String key = null;
        if (idempotencyHeader != null && !idempotencyHeader.isBlank()) {
            key = "web:" + idempotencyHeader.trim();
        }
        return createFromChannel(actor.clientId(), actor.username(), command, CreditChannel.WEB, key);
    }

    /**
     * Single entry point used by both the REST/Web channel and the MCP/Telegram channel.
     * The caller must already be bound to a verified Keycloak identity.
     */
    @Transactional
    public CreationOutcome createFromChannel(String clientId, String clientUsername, CreateCreditRequest command,
                                             CreditChannel channel, String fullIdempotencyKey) {
        if (clientId == null || clientId.isBlank()) {
            throw new BadRequestException("A verified client identity is required.");
        }
        BigDecimal amount = validateAmount(command.amount());
        int durationMonths = validateDuration(command.durationMonths());
        String idempotencyKey = normalizeIdempotencyKey(fullIdempotencyKey);

        if (idempotencyKey != null) {
            var existing = requests.findByClientIdAndIdempotencyKey(clientId, idempotencyKey);
            if (existing.isPresent()) {
                return new CreationOutcome(existing.get(), true);
            }
        }

        Instant now = clock.instant();
        CreditRequest request = new CreditRequest(
                nextReference(),
                clientId,
                clientUsername == null || clientUsername.isBlank() ? clientId : clientUsername,
                amount,
                durationMonths,
                channel,
                now,
                idempotencyKey);
        request = requests.saveAndFlush(request);

        CreditEvent createdEvent = CreditEvent.created(request, UUID.randomUUID().toString(), now);
        publishAfterCommit(createdEvent);
        return new CreationOutcome(request, false);
    }

    @Transactional(readOnly = true)
    public List<CreditRequest> listForActor(Actor actor, CreditStatus status, CreditChannel channel) {
        List<CreditRequest> source = actor.isAdvisor()
                ? requests.findAllByOrderByCreatedAtDesc()
                : requests.findByClientIdOrderByCreatedAtDesc(actor.clientId());
        return source.stream()
                .filter(request -> status == null || request.getStatus() == status)
                .filter(request -> channel == null || request.getChannel() == channel)
                .toList();
    }

    @Transactional(readOnly = true)
    public CreditRequest getForActor(String reference, Actor actor) {
        CreditRequest request = findByReference(reference);
        if (!actor.isAdvisor() && !request.getClientId().equals(actor.clientId())) {
            throw new AccessDeniedException("You can only view your own credit requests.");
        }
        return request;
    }

    @Transactional(readOnly = true)
    public CreditRequest findByReference(String reference) {
        String normalized = reference == null ? "" : reference.trim().toUpperCase(Locale.ROOT);
        return requests.findByReference(normalized)
                .orElseThrow(() -> new NotFoundException("Credit request " + normalized + " was not found."));
    }

    @Transactional
    public CreditRequest decide(String reference, String advisorUsername, Decision decision, String reason) {
        if (decision == null) {
            throw new BadRequestException("Decision is required.");
        }
        String cleanReason = reason == null ? "" : reason.trim();
        if (cleanReason.length() < 3 || cleanReason.length() > 500) {
            throw new BadRequestException("A decision reason of 3 to 500 characters is required.");
        }
        CreditRequest request = findByReference(reference);
        if (request.getStatus() != CreditStatus.PENDING) {
            throw new ConflictException("Credit request " + request.getReference()
                    + " was already " + request.getStatus().name().toLowerCase(Locale.ROOT) + ".");
        }
        Instant now = clock.instant();
        request.recordDecision(decision, cleanReason, advisorUsername, now);
        request = requests.saveAndFlush(request);

        CreditEvent decidedEvent = CreditEvent.decided(request, UUID.randomUUID().toString(), now);
        publishAfterCommit(decidedEvent);
        return request;
    }

    private void publishAfterCommit(CreditEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    eventPublisher.publish(event);
                }
            });
        } else {
            eventPublisher.publish(event);
        }
    }

    private BigDecimal validateAmount(BigDecimal rawAmount) {
        if (rawAmount == null) {
            throw new BadRequestException("Amount is required.");
        }
        BigDecimal amount = rawAmount.setScale(2, RoundingMode.HALF_UP);
        if (amount.compareTo(MIN_AMOUNT) < 0 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw new BadRequestException("Amount must be between MAD 1,000 and MAD 500,000.");
        }
        return amount;
    }

    private int validateDuration(Integer rawDuration) {
        if (rawDuration == null) {
            throw new BadRequestException("Duration is required.");
        }
        if (rawDuration < MIN_DURATION_MONTHS || rawDuration > MAX_DURATION_MONTHS) {
            throw new BadRequestException("Duration must be between 6 and 84 months.");
        }
        return rawDuration;
    }

    private String normalizeIdempotencyKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return null;
        }
        String key = rawKey.trim();
        if (key.length() > 120) {
            throw new BadRequestException("Idempotency key must not exceed 120 characters.");
        }
        return key;
    }

    private String nextReference() {
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder suffix = new StringBuilder(6);
            for (int i = 0; i < 6; i++) {
                suffix.append(REFERENCE_ALPHABET.charAt(secureRandom.nextInt(REFERENCE_ALPHABET.length())));
            }
            String candidate = "LB-CR-" + suffix;
            if (!requests.existsByReference(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not allocate a unique credit reference.");
    }
}
