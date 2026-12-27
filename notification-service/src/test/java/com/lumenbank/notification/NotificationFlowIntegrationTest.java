package com.lumenbank.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lumenbank.notification.repository.NotificationRepository;
import com.lumenbank.notification.service.NotificationIngestService;
import com.lumenbank.notification.service.NotificationIngestService.IngestOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "lumen.kafka.enabled=false",
        "eureka.client.enabled=false",
        "spring.cloud.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:notification-flow-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
class NotificationFlowIntegrationTest {

    private static final String AMINA_ID = "11111111-1111-4111-8111-111111111111";
    private static final String YOUSSEF_ID = "22222222-2222-4222-8222-222222222222";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private NotificationIngestService ingestService;
    @Autowired
    private NotificationRepository repository;

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    @Test
    void duplicateDecisionEventDeliveryPersistsExactlyOneNotification() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String payload = decisionEvent(eventId, "LB-CR-AAAAAA", AMINA_ID, "amina.client", "ACCEPTED",
                "Verified income documents");

        assertThat(ingestService.ingest("LB-CR-AAAAAA", payload)).isEqualTo(IngestOutcome.CREATED);
        assertThat(ingestService.ingest("LB-CR-AAAAAA", payload)).isEqualTo(IngestOutcome.DUPLICATE_IGNORED);
        assertThat(ingestService.ingest("LB-CR-AAAAAA", payload)).isEqualTo(IngestOutcome.DUPLICATE_IGNORED);

        assertThat(repository.count()).isEqualTo(1);
        assertThat(repository.existsByEventId(eventId)).isTrue();

        // A different decision event (new eventId) is not a duplicate and is stored separately.
        String secondEventId = UUID.randomUUID().toString();
        assertThat(ingestService.ingest("LB-CR-BBBBBB",
                decisionEvent(secondEventId, "LB-CR-BBBBBB", AMINA_ID, "amina.client", "REFUSED",
                        "Debt ratio too high"))).isEqualTo(IngestOutcome.CREATED);
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    void creationEventsAndMalformedPayloadsDoNotCreateNotifications() throws Exception {
        String creation = """
                {"eventId":"evt-create-1","eventType":"CREDIT_REQUEST_CREATED","reference":"LB-CR-CCCCCC",
                 "occurredAt":"2026-12-27T10:00:00Z","clientId":"%s","clientUsername":"amina.client",
                 "amount":20000,"durationMonths":24,"channel":"WEB","depositedAt":"2026-12-27T10:00:00Z"}
                """.formatted(AMINA_ID);

        assertThat(ingestService.ingest("LB-CR-CCCCCC", creation)).isEqualTo(IngestOutcome.IGNORED_NOT_DECISION);
        assertThat(ingestService.ingest("bad", "{not-json")).isEqualTo(IngestOutcome.IGNORED_INVALID);
        assertThat(ingestService.ingest("bad", "{\"eventType\":\"CREDIT_REQUEST_DECIDED\"}"))
                .isEqualTo(IngestOutcome.IGNORED_INVALID);
        assertThat(repository.count()).isZero();
    }

    @Test
    void clientListsOnlyOwnNotificationsAndCanMarkThemRead() throws Exception {
        ingestService.ingest("LB-CR-AMINA1", decisionEvent(UUID.randomUUID().toString(),
                "LB-CR-AMINA1", AMINA_ID, "amina.client", "REFUSED", "Insufficient seniority"));
        ingestService.ingest("LB-CR-AMINA2", decisionEvent(UUID.randomUUID().toString(),
                "LB-CR-AMINA2", AMINA_ID, "amina.client", "ACCEPTED", "Stable income"));
        ingestService.ingest("LB-CR-YOUS1", decisionEvent(UUID.randomUUID().toString(),
                "LB-CR-YOUS1", YOUSSEF_ID, "youssef.client", "ACCEPTED", "Stable income"));

        MvcResult list = mockMvc.perform(get("/api/notifications").with(client(AMINA_ID, "amina.client")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].reference").value("LB-CR-AMINA2"))
                .andExpect(jsonPath("$[0].read").value(false))
                .andReturn();
        JsonNode listJson = objectMapper.readTree(list.getResponse().getContentAsString());
        String notificationId = listJson.get(0).get("id").asText();

        mockMvc.perform(get("/api/notifications/unread-count").with(client(AMINA_ID, "amina.client")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(2));

        // Another client cannot see or update Amina's notification.
        mockMvc.perform(get("/api/notifications").with(client(YOUSSEF_ID, "youssef.client")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].reference").value("LB-CR-YOUS1"));
        mockMvc.perform(post("/api/notifications/{id}/read", notificationId)
                        .with(client(YOUSSEF_ID, "youssef.client")))
                .andExpect(status().isForbidden());

        // Clients and advisors have distinct access.
        mockMvc.perform(get("/api/notifications").with(advisor()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/notifications"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/notifications/{id}/read", notificationId)
                        .with(client(AMINA_ID, "amina.client")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.read").value(true))
                .andExpect(jsonPath("$.readAt").isNotEmpty());
        mockMvc.perform(get("/api/notifications/unread-count").with(client(AMINA_ID, "amina.client")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1));

        mockMvc.perform(post("/api/notifications/read-all").with(client(AMINA_ID, "amina.client")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updated").value(1));
        mockMvc.perform(get("/api/notifications/unread-count").with(client(AMINA_ID, "amina.client")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0));
    }

    private String decisionEvent(String eventId, String reference, String clientId, String username,
                                 String decision, String reason) throws Exception {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("eventId", eventId);
        payload.put("eventType", "CREDIT_REQUEST_DECIDED");
        payload.put("reference", reference);
        payload.put("occurredAt", Instant.now().toString());
        payload.put("clientId", clientId);
        payload.put("clientUsername", username);
        payload.put("amount", 25000);
        payload.put("durationMonths", 24);
        payload.put("channel", "WEB");
        payload.put("depositedAt", Instant.now().minusSeconds(90).toString());
        payload.put("decision", decision);
        payload.put("reason", reason);
        payload.put("decidedBy", "nadia.advisor");
        payload.put("decidedAt", Instant.now().toString());
        return objectMapper.writeValueAsString(payload);
    }

    private JwtRequestPostProcessor client(String id, String username) {
        return jwt()
                .authorities(new SimpleGrantedAuthority("CLIENT"))
                .jwt(builder -> builder
                        .subject(id)
                        .claim("preferred_username", username)
                        .claim("realm_access", Map.of("roles", List.of("CLIENT"))));
    }

    private JwtRequestPostProcessor advisor() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ADVISOR"))
                .jwt(builder -> builder
                        .subject("33333333-3333-4333-8333-333333333333")
                        .claim("preferred_username", "nadia.advisor")
                        .claim("realm_access", Map.of("roles", List.of("ADVISOR"))));
    }
}
