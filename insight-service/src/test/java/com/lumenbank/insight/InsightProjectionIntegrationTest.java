package com.lumenbank.insight;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lumenbank.insight.repository.CreditRequestViewRepository;
import com.lumenbank.insight.repository.ProcessedEventRepository;
import com.lumenbank.insight.repository.ProjectionStateRepository;
import com.lumenbank.insight.service.ProjectionService;
import com.lumenbank.insight.service.ProjectionService.ApplyOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "lumen.kafka.enabled=false",
        "eureka.client.enabled=false",
        "spring.cloud.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:insight-flow-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
class InsightProjectionIntegrationTest {

    private static final String R1 = "LB-CR-R1R1R1";
    private static final String R2 = "LB-CR-R2R2R2";
    private static final String R3 = "LB-CR-R3R3R3";
    private static final String AMINA_ID = "11111111-1111-4111-8111-111111111111";
    private static final String YOUSSEF_ID = "22222222-2222-4222-8222-222222222222";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private ProjectionService projectionService;
    @Autowired
    private ProcessedEventRepository eventRepository;
    @Autowired
    private CreditRequestViewRepository viewRepository;
    @Autowired
    private ProjectionStateRepository stateRepository;

    @BeforeEach
    void clean() {
        eventRepository.deleteAll();
        viewRepository.deleteAll();
        stateRepository.deleteAll();
    }

    @Test
    void projectsBothChannelsAndBuildsIdempotentDashboardMetricsWithDepositPeriodFilter() throws Exception {
        String eventR1Created = createdEvent(R1, AMINA_ID, "amina.client", "32000", 36, "WEB",
                "2026-12-20T10:00:00Z", "evt-r1-created");
        String eventR1Decided = decidedEvent(R1, AMINA_ID, "amina.client", "32000", 36, "WEB",
                "2026-12-20T10:00:00Z", "2026-12-20T10:00:40Z", "ACCEPTED", "Stable income", "evt-r1-decided");
        String eventR2Created = createdEvent(R2, YOUSSEF_ID, "youssef.client", "18500", 24, "TELEGRAM",
                "2026-12-26T09:00:00Z", "evt-r2-created");
        String eventR2Decided = decidedEvent(R2, YOUSSEF_ID, "youssef.client", "18500", 24, "TELEGRAM",
                "2026-12-26T09:00:00Z", "2026-12-26T09:02:00Z", "REFUSED", "Debt ratio above policy", "evt-r2-decided");
        String eventR3Created = createdEvent(R3, AMINA_ID, "amina.client", "9000", 12, "WEB",
                "2026-12-27T08:00:00Z", "evt-r3-created");

        assertThat(projectionService.apply(R1, eventR1Created)).isEqualTo(ApplyOutcome.APPLIED_CREATED);
        assertThat(projectionService.apply(R1, eventR1Decided)).isEqualTo(ApplyOutcome.APPLIED_DECISION);
        assertThat(projectionService.apply(R2, eventR2Created)).isEqualTo(ApplyOutcome.APPLIED_CREATED);
        assertThat(projectionService.apply(R2, eventR2Decided)).isEqualTo(ApplyOutcome.APPLIED_DECISION);
        assertThat(projectionService.apply(R3, eventR3Created)).isEqualTo(ApplyOutcome.APPLIED_CREATED);

        // Replaying the same decision event (same eventId) must not change the projection or the metrics.
        assertThat(projectionService.apply(R2, eventR2Decided)).isEqualTo(ApplyOutcome.DUPLICATE_IGNORED);
        assertThat(projectionService.apply(R1, eventR1Created)).isEqualTo(ApplyOutcome.DUPLICATE_IGNORED);

        assertThat(viewRepository.count()).isEqualTo(3);
        assertThat(eventRepository.count()).isEqualTo(5);

        // All-time dashboard: 3 requests, 1 pending, 1 accepted, 1 refused, average delay = (40 + 120) / 2 = 80s.
        mockMvc.perform(get("/api/insights/dashboard").with(advisor()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.pending").value(1))
                .andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.refused").value(1))
                .andExpect(jsonPath("$.processed").value(2))
                .andExpect(jsonPath("$.averageDecisionDelaySeconds").value(80.0))
                .andExpect(jsonPath("$.byChannel.WEB.total").value(2))
                .andExpect(jsonPath("$.byChannel.WEB.accepted").value(1))
                .andExpect(jsonPath("$.byChannel.WEB.pending").value(1))
                .andExpect(jsonPath("$.byChannel.TELEGRAM.total").value(1))
                .andExpect(jsonPath("$.byChannel.TELEGRAM.refused").value(1))
                .andExpect(jsonPath("$.projection.eventsProcessed").value(5))
                .andExpect(jsonPath("$.projection.requestsProjected").value(3))
                .andExpect(jsonPath("$.projection.duplicateEventsIgnored").value(2))
                .andExpect(jsonPath("$.projection.consumerGroup").value("lumen-insight-projection"));

        // Filter by deposit period: only R2 (refused, 120s) and R3 (pending) were deposited from Dec 26 onward.
        mockMvc.perform(get("/api/insights/dashboard")
                        .param("from", "2026-12-26T00:00:00Z")
                        .param("to", "2026-12-31T23:59:59Z")
                        .with(advisor()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.pending").value(1))
                .andExpect(jsonPath("$.accepted").value(0))
                .andExpect(jsonPath("$.refused").value(1))
                .andExpect(jsonPath("$.processed").value(1))
                .andExpect(jsonPath("$.averageDecisionDelaySeconds").value(120.0))
                .andExpect(jsonPath("$.byChannel.WEB.total").value(1))
                .andExpect(jsonPath("$.byChannel.TELEGRAM.refused").value(1));

        // A window with only a pending request has no decision delay sample.
        mockMvc.perform(get("/api/insights/dashboard")
                        .param("from", "2026-12-27T00:00:00Z")
                        .with(advisor()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.averageDecisionDelaySeconds").isEmpty());
    }

    @Test
    void dashboardAndProjectionApisAreAdvisorOnly() throws Exception {
        mockMvc.perform(get("/api/insights/dashboard"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/insights/dashboard").with(client()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/insights/events").with(client()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/insights/dashboard").with(advisor()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.averageDecisionDelaySeconds").isEmpty());
    }

    @Test
    void eventLogAndPerReferenceTimelineExposeAuditHistory() throws Exception {
        projectionService.apply(R2, createdEvent(R2, YOUSSEF_ID, "youssef.client", "18500", 24, "TELEGRAM",
                "2026-12-26T09:00:00Z", "evt-r2-created"));
        projectionService.apply(R2, decidedEvent(R2, YOUSSEF_ID, "youssef.client", "18500", 24, "TELEGRAM",
                "2026-12-26T09:00:00Z", "2026-12-26T09:02:00Z", "REFUSED", "Debt ratio above policy", "evt-r2-decided"));

        mockMvc.perform(get("/api/insights/events").param("limit", "10").with(advisor()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].eventType").value("CREDIT_REQUEST_DECIDED"))
                .andExpect(jsonPath("$[0].projectedStatus").value("REFUSED"));

        mockMvc.perform(get("/api/insights/requests/{ref}/timeline", R2.toLowerCase()).with(advisor()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reference").value(R2))
                .andExpect(jsonPath("$.status").value("REFUSED"))
                .andExpect(jsonPath("$.clientUsername").value("youssef.client"))
                .andExpect(jsonPath("$.decisionReason").value("Debt ratio above policy"))
                .andExpect(jsonPath("$.events.length()").value(2))
                .andExpect(jsonPath("$.events[0].eventType").value("CREDIT_REQUEST_CREATED"))
                .andExpect(jsonPath("$.events[0].occurredAt").value("2026-12-26T09:00:00Z"))
                .andExpect(jsonPath("$.events[1].eventType").value("CREDIT_REQUEST_DECIDED"))
                .andExpect(jsonPath("$.events[1].eventId").value("evt-r2-decided"));

        mockMvc.perform(get("/api/insights/requests/{ref}/timeline", "LB-CR-UNKNOWN").with(advisor()))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/insights/events").with(client()))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidPeriodAndUnsupportedEventsAreHandledSafely() throws Exception {
        mockMvc.perform(get("/api/insights/dashboard")
                        .param("from", "2026-12-28T00:00:00Z")
                        .param("to", "2026-12-01T00:00:00Z")
                        .with(advisor()))
                .andExpect(status().isBadRequest());

        assertThat(projectionService.apply("x", "{broken")).isEqualTo(ApplyOutcome.IGNORED_INVALID);
        assertThat(projectionService.apply("x", "{\"eventId\":\"e1\",\"eventType\":\"OTHER\",\"reference\":\"LB-CR-X\"}"))
                .isEqualTo(ApplyOutcome.IGNORED_INVALID);
        assertThat(viewRepository.count()).isZero();
        assertThat(eventRepository.count()).isZero();
    }

    private String createdEvent(String reference, String clientId, String username, String amount,
                                int duration, String channel, String depositedAt, String eventId) throws Exception {
        Map<String, Object> payload = baseEvent(reference, clientId, username, amount, duration, channel,
                depositedAt, eventId, "CREDIT_REQUEST_CREATED", depositedAt);
        return objectMapper.writeValueAsString(payload);
    }

    private String decidedEvent(String reference, String clientId, String username, String amount,
                                int duration, String channel, String depositedAt, String decidedAt,
                                String decision, String reason, String eventId) throws Exception {
        Map<String, Object> payload = baseEvent(reference, clientId, username, amount, duration, channel,
                depositedAt, eventId, "CREDIT_REQUEST_DECIDED", decidedAt);
        payload.put("decision", decision);
        payload.put("reason", reason);
        payload.put("decidedBy", "nadia.advisor");
        payload.put("decidedAt", Instant.parse(decidedAt).toString());
        return objectMapper.writeValueAsString(payload);
    }

    private Map<String, Object> baseEvent(String reference, String clientId, String username, String amount,
                                          int duration, String channel, String depositedAt, String eventId,
                                          String eventType, String occurredAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId == null ? UUID.randomUUID().toString() : eventId);
        payload.put("eventType", eventType);
        payload.put("reference", reference);
        payload.put("occurredAt", Instant.parse(occurredAt).toString());
        payload.put("requestId", UUID.randomUUID().toString());
        payload.put("clientId", clientId);
        payload.put("clientUsername", username);
        payload.put("amount", new java.math.BigDecimal(amount));
        payload.put("durationMonths", duration);
        payload.put("channel", channel);
        payload.put("depositedAt", Instant.parse(depositedAt).toString());
        if ("CREDIT_REQUEST_DECIDED".equals(eventType)) {
            payload.put("occurredAt", Instant.parse(depositedAt).plusSeconds(50).toString());
        }
        return payload;
    }

    private JwtRequestPostProcessor advisor() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ADVISOR"))
                .jwt(builder -> builder
                        .subject("33333333-3333-4333-8333-333333333333")
                        .claim("preferred_username", "nadia.advisor")
                        .claim("realm_access", Map.of("roles", List.of("ADVISOR"))));
    }

    private JwtRequestPostProcessor client() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("CLIENT"))
                .jwt(builder -> builder
                        .subject(AMINA_ID)
                        .claim("preferred_username", "amina.client")
                        .claim("realm_access", Map.of("roles", List.of("CLIENT"))));
    }
}
