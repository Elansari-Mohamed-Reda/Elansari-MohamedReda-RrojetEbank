package com.lumenbank.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "eureka.client.enabled=false",
                "spring.cloud.discovery.enabled=false"
        })
@AutoConfigureWebTestClient
class GatewaySecurityTest {

    @Autowired
    private WebTestClient webTestClient;

    @Test
    void anonymousApiRequestIsRejectedWith401() {
        webTestClient.get().uri("/api/credit/requests")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void sandboxBotEndpointsArePublic() {
        // No downstream service is running in this test: a public route will fail
        // at routing time (5xx) rather than being blocked at authentication (401).
        webTestClient.get().uri("/api/bot/info")
                .exchange()
                .expectStatus().value(status -> org.assertj.core.api.Assertions
                        .assertThat(status).isNotIn(401, 403));
    }

    @Test
    void authenticatedCallerPassesSecurityLayerForAdvisorPath() {
        webTestClient.mutateWith(SecurityMockServerConfigurers.mockJwt())
                .get().uri("/api/insights/dashboard")
                .exchange()
                .expectStatus().value(status -> org.assertj.core.api.Assertions
                        .assertThat(status).isNotIn(401, 403));
    }
}
