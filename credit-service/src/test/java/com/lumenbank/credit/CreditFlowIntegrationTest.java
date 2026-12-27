package com.lumenbank.credit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lumenbank.credit.event.CreditEvent;
import com.lumenbank.credit.event.CreditEventPublisher;
import com.lumenbank.credit.repository.CreditRequestRepository;
import com.lumenbank.credit.repository.TelegramAccountRepository;
import com.lumenbank.credit.repository.TelegramLinkCodeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "lumen.kafka.enabled=false",
        "eureka.client.enabled=false",
        "spring.cloud.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:credit-flow-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
class CreditFlowIntegrationTest {

    private static final String AMINA_ID = "11111111-1111-4111-8111-111111111111";
    private static final String YOUSSEF_ID = "22222222-2222-4222-8222-222222222222";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private CreditRequestRepository requestRepository;
    @Autowired
    private TelegramAccountRepository accountRepository;
    @Autowired
    private TelegramLinkCodeRepository linkCodeRepository;

    @MockitoBean
    private CreditEventPublisher eventPublisher;

    @BeforeEach
    void cleanState() {
        requestRepository.deleteAll();
        accountRepository.deleteAll();
        linkCodeRepository.deleteAll();
        reset(eventPublisher);
    }

    @Test
    void clientSubmissionIsPersistedAndCreationEventPublishedAfterCommitWithIdempotency() throws Exception {
        String body = """
                {"amount": 25000, "durationMonths": 24}
                """;

        MvcResult first = mockMvc.perform(post("/api/credit/requests")
                        .with(aminaClient())
                        .header("Idempotency-Key", "overview-form-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reference").value(org.hamcrest.Matchers.startsWith("LB-CR-")))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.channel").value("WEB"))
                .andExpect(jsonPath("$.amount").value(25000.0))
                .andExpect(jsonPath("$.durationMonths").value(24))
                .andExpect(jsonPath("$.depositedAt").isNotEmpty())
                .andReturn();
        String reference = objectMapper.readTree(first.getResponse().getContentAsString()).get("reference").asText();

        ArgumentCaptor<CreditEvent> captor = ArgumentCaptor.forClass(CreditEvent.class);
        verify(eventPublisher, times(1)).publish(captor.capture());
        CreditEvent event = captor.getValue();
        assertThat(event.eventType()).isEqualTo(CreditEvent.CREATED);
        assertThat(event.eventId()).isNotBlank();
        assertThat(event.reference()).isEqualTo(reference);
        assertThat(event.clientId()).isEqualTo(AMINA_ID);
        assertThat(event.channel()).isEqualTo("WEB");
        assertThat(event.amount()).isEqualByComparingTo(new BigDecimal("25000.00"));
        assertThat(event.decision()).isNull();

        // Same client + same idempotency key returns the original request and emits no second event.
        mockMvc.perform(post("/api/credit/requests")
                        .with(aminaClient())
                        .header("Idempotency-Key", "overview-form-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reference").value(reference));
        assertThat(requestRepository.count()).isEqualTo(1);
        verify(eventPublisher, times(1)).publish(any());
    }

    @Test
    void invalidAmountOrDurationIsRejectedWithoutEvent() throws Exception {
        mockMvc.perform(post("/api/credit/requests")
                        .with(aminaClient())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 500, \"durationMonths\": 24}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/credit/requests")
                        .with(aminaClient())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 10000, \"durationMonths\": 5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        assertThat(requestRepository.count()).isZero();
        verify(eventPublisher, never()).publish(any());
    }

    @Test
    void clientCannotReadOrDecideAnotherClientsRequestAndOnlyAdvisorDecides() throws Exception {
        String reference = submitWebRequest(aminaClient(), "18000", 18);

        mockMvc.perform(get("/api/credit/requests/{ref}", reference).with(youssefClient()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/credit/requests").with(youssefClient()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        mockMvc.perform(post("/api/credit/requests/{ref}/decision", reference)
                        .with(aminaClient())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPTED\",\"reason\":\"Client tries to self-approve\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/credit/requests/{ref}/decision", reference)
                        .with(youssefClient())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPTED\",\"reason\":\"Other client tries to approve\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/credit/requests/{ref}", reference))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/credit/requests/{ref}", reference).with(advisor()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void advisorDecisionIsRetainedAndEmitsSingleDecisionEvent() throws Exception {
        String reference = submitWebRequest(aminaClient(), "32000", 36);

        mockMvc.perform(get("/api/credit/requests").with(advisor()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].reference").value(reference));

        mockMvc.perform(post("/api/credit/requests/{ref}/decision", reference)
                        .with(advisor())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPTED\",\"reason\":\"Stable income and clean repayment history\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.decidedBy").value("nadia.advisor"))
                .andExpect(jsonPath("$.decisionReason").value("Stable income and clean repayment history"))
                .andExpect(jsonPath("$.decidedAt").isNotEmpty())
                .andExpect(jsonPath("$.decisionDelaySeconds").isNumber());

        ArgumentCaptor<CreditEvent> captor = ArgumentCaptor.forClass(CreditEvent.class);
        verify(eventPublisher, times(2)).publish(captor.capture());
        CreditEvent decisionEvent = captor.getAllValues().get(1);
        assertThat(decisionEvent.eventType()).isEqualTo(CreditEvent.DECIDED);
        assertThat(decisionEvent.eventId()).isNotBlank().isNotEqualTo(captor.getAllValues().get(0).eventId());
        assertThat(decisionEvent.reference()).isEqualTo(reference);
        assertThat(decisionEvent.decision()).isEqualTo("ACCEPTED");
        assertThat(decisionEvent.reason()).isEqualTo("Stable income and clean repayment history");
        assertThat(decisionEvent.decidedBy()).isEqualTo("nadia.advisor");
        assertThat(decisionEvent.depositedAt()).isNotNull();
        assertThat(decisionEvent.decidedAt()).isNotNull();

        // Decisions are immutable: a second decision is refused and the first one is retained.
        mockMvc.perform(post("/api/credit/requests/{ref}/decision", reference)
                        .with(advisor())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REFUSED\",\"reason\":\"Attempt to overwrite the decision\"}"))
                .andExpect(status().isConflict());

        mockMvc.perform(get("/api/credit/requests/{ref}", reference).with(aminaClient()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.decisionReason").value("Stable income and clean repayment history"));

        verify(eventPublisher, times(2)).publish(any());
    }

    @Test
    void advisorMustProvideReasonForDecision() throws Exception {
        String reference = submitWebRequest(aminaClient(), "12000", 12);
        mockMvc.perform(post("/api/credit/requests/{ref}/decision", reference)
                        .with(advisor())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REFUSED\",\"reason\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verify(eventPublisher, times(1)).publish(any());
    }

    @Test
    void mcpEndpointRequiresBotRoleAndExposesTools() throws Exception {
        String initialize = """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1"}}}
                """;
        mockMvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).content(initialize))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/mcp").with(aminaClient()).contentType(MediaType.APPLICATION_JSON).content(initialize))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/mcp").with(mcpBot()).contentType(MediaType.APPLICATION_JSON).content(initialize))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.protocolVersion").value("2025-06-18"))
                .andExpect(jsonPath("$.result.serverInfo.name").value("lumen-credit-mcp"));

        mockMvc.perform(post("/mcp").with(mcpBot()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.tools.length()").value(4))
                .andExpect(jsonPath("$.result.tools[2].name").value("submit_credit_request"))
                .andExpect(jsonPath("$.result.tools[2].inputSchema.required[0]").value("chatId"));

        mockMvc.perform(post("/mcp").with(mcpBot()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))
                .andExpect(status().isAccepted());
    }

    @Test
    void telegramLinkAndMcpSubmissionBindRequestToVerifiedClient() throws Exception {
        String chatId = "sandbox-test-chat";
        String code = createLinkCode(aminaClient());

        // Bot tool call with an unlinked chat is a tool error, not a server error.
        JsonNode unlinked = callTool(mcpBot(), "submit_credit_request", Map.of(
                "chatId", chatId, "amount", 15000, "durationMonths", 12, "idempotencyKey", "conv-unlinked"));
        assertThat(unlinked.path("result").path("isError").asBoolean()).isTrue();
        assertThat(requestRepository.count()).isZero();

        JsonNode linked = callTool(mcpBot(), "link_telegram_account", Map.of("code", code, "chatId", chatId));
        assertThat(linked.path("result").path("isError").asBoolean()).isFalse();
        assertThat(linked.path("result").path("structuredContent").path("linked").asBoolean()).isTrue();
        assertThat(linked.path("result").path("structuredContent").path("clientUsername").asText())
                .isEqualTo("amina.client");

        // Link code is single use.
        JsonNode reused = callTool(mcpBot(), "link_telegram_account", Map.of("code", code, "chatId", "sandbox-other"));
        assertThat(reused.path("result").path("isError").asBoolean()).isTrue();

        JsonNode first = callTool(mcpBot(), "submit_credit_request", Map.of(
                "chatId", chatId, "amount", 18500, "durationMonths", 24, "idempotencyKey", "conv-001"));
        assertThat(first.path("result").path("isError").asBoolean()).isFalse();
        JsonNode firstStructured = first.path("result").path("structuredContent");
        String reference = firstStructured.path("reference").asText();
        assertThat(reference).startsWith("LB-CR-");
        assertThat(firstStructured.path("channel").asText()).isEqualTo("TELEGRAM");
        assertThat(firstStructured.path("clientUsername").asText()).isEqualTo("amina.client");
        assertThat(firstStructured.path("idempotentReplay").asBoolean()).isFalse();

        // Retrying the confirmed turn with the same idempotency key reuses the request.
        JsonNode retry = callTool(mcpBot(), "submit_credit_request", Map.of(
                "chatId", chatId, "amount", 18500, "durationMonths", 24, "idempotencyKey", "conv-001"));
        assertThat(retry.path("result").path("structuredContent").path("reference").asText()).isEqualTo(reference);
        assertThat(retry.path("result").path("structuredContent").path("idempotentReplay").asBoolean()).isTrue();
        assertThat(requestRepository.count()).isEqualTo(1);

        // The same request is visible in the client's Angular space and invisible to another client.
        mockMvc.perform(get("/api/credit/requests").with(aminaClient()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].reference").value(reference))
                .andExpect(jsonPath("$[0].channel").value("TELEGRAM"));
        mockMvc.perform(get("/api/credit/requests/{ref}", reference).with(youssefClient()))
                .andExpect(status().isForbidden());

        // A different conversation key creates a second request; events keep distinct ids.
        JsonNode second = callTool(mcpBot(), "submit_credit_request", Map.of(
                "chatId", chatId, "amount", 22000, "durationMonths", 18, "idempotencyKey", "conv-002"));
        assertThat(second.path("result").path("structuredContent").path("reference").asText())
                .isNotEqualTo(reference);
        assertThat(requestRepository.count()).isEqualTo(2);

        ArgumentCaptor<CreditEvent> captor = ArgumentCaptor.forClass(CreditEvent.class);
        verify(eventPublisher, times(2)).publish(captor.capture());
        List<CreditEvent> events = captor.getAllValues();
        assertThat(events).allMatch(event -> event.eventType().equals(CreditEvent.CREATED));
        assertThat(events).allMatch(event -> event.clientId().equals(AMINA_ID));
        assertThat(events).allMatch(event -> event.channel().equals("TELEGRAM"));
        assertThat(events.get(0).eventId()).isNotEqualTo(events.get(1).eventId());

        JsonNode status = callTool(mcpBot(), "get_credit_request_status", Map.of(
                "chatId", chatId, "reference", reference));
        assertThat(status.path("result").path("structuredContent").path("status").asText()).isEqualTo("PENDING");

        JsonNode linkedClient = callTool(mcpBot(), "get_linked_client", Map.of("chatId", chatId));
        assertThat(linkedClient.path("result").path("structuredContent").path("linked").asBoolean()).isTrue();
    }

    @Test
    void telegramLinkStatusAndUnlinkAreScopedToTheAuthenticatedClient() throws Exception {
        String chatId = "sandbox-status-chat";
        String code = createLinkCode(aminaClient());
        callTool(mcpBot(), "link_telegram_account", Map.of("code", code, "chatId", chatId));

        mockMvc.perform(get("/api/credit/telegram/status").with(aminaClient()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.linked").value(true))
                .andExpect(jsonPath("$.chatLabel").value("Telegram Sandbox"));
        mockMvc.perform(get("/api/credit/telegram/status").with(youssefClient()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.linked").value(false));

        mockMvc.perform(delete("/api/credit/telegram/link").with(aminaClient()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/credit/telegram/status").with(aminaClient()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.linked").value(false));

        JsonNode afterUnlink = callTool(mcpBot(), "submit_credit_request", Map.of(
                "chatId", chatId, "amount", 15000, "durationMonths", 12, "idempotencyKey", "after-unlink"));
        assertThat(afterUnlink.path("result").path("isError").asBoolean()).isTrue();
        assertThat(requestRepository.count()).isZero();
    }

    private String submitWebRequest(JwtRequestPostProcessor actor, String amount, int duration) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/credit/requests")
                        .with(actor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":" + amount + ",\"durationMonths\":" + duration + "}"))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("reference").asText();
    }

    private String createLinkCode(JwtRequestPostProcessor actor) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/credit/telegram/link-codes").with(actor))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").isNotEmpty())
                .andExpect(jsonPath("$.deepLink").value(org.hamcrest.Matchers.containsString("?start=")))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("code").asText();
    }

    private JsonNode callTool(JwtRequestPostProcessor actor, String toolName, Map<String, Object> arguments) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of(
                "jsonrpc", "2.0",
                "id", 42,
                "method", "tools/call",
                "params", Map.of("name", toolName, "arguments", arguments)));
        MvcResult result = mockMvc.perform(post("/mcp")
                        .with(actor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private JwtRequestPostProcessor aminaClient() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("CLIENT"))
                .jwt(builder -> builder
                        .subject(AMINA_ID)
                        .claim("preferred_username", "amina.client")
                        .claim("realm_access", Map.of("roles", List.of("CLIENT"))));
    }

    private JwtRequestPostProcessor youssefClient() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("CLIENT"))
                .jwt(builder -> builder
                        .subject(YOUSSEF_ID)
                        .claim("preferred_username", "youssef.client")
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

    private JwtRequestPostProcessor mcpBot() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("MCP_BOT"))
                .jwt(builder -> builder
                        .subject("service-account-lumen-mcp-bot")
                        .claim("preferred_username", "service-account-lumen-mcp-bot")
                        .claim("realm_access", Map.of("roles", List.of("MCP_BOT"))));
    }
}
