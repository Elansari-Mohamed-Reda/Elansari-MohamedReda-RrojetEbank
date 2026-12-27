package com.lumenbank.bot.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Instant;

/**
 * Obtains and caches an OAuth2 client_credentials token for the MCP_BOT service account.
 */
@Component
public class KeycloakTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(KeycloakTokenProvider.class);

    private final RestClient restClient;
    private final String tokenUri;
    private final String clientId;
    private final String clientSecret;

    private volatile CachedToken cachedToken;

    private record CachedToken(String value, Instant expiresAt) {
    }

    public KeycloakTokenProvider(RestClient.Builder builder,
                                 @Value("${lumen.keycloak.token-uri}") String tokenUri,
                                 @Value("${lumen.keycloak.client-id}") String clientId,
                                 @Value("${lumen.keycloak.client-secret}") String clientSecret) {
        this.restClient = builder.build();
        this.tokenUri = tokenUri;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    public synchronized String getToken() {
        CachedToken current = cachedToken;
        if (current != null && Instant.now().isBefore(current.expiresAt().minusSeconds(30))) {
            return current.value();
        }
        try {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", "client_credentials");
            JsonNode response = restClient.post()
                    .uri(tokenUri)
                    .headers(headers -> headers.setBasicAuth(clientId, clientSecret))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class);
            if (response == null || !response.hasNonNull("access_token")) {
                throw new McpException("Keycloak did not return a service access token.");
            }
            String token = response.get("access_token").asText();
            long expiresIn = response.path("expires_in").asLong(300);
            cachedToken = new CachedToken(token, Instant.now().plusSeconds(expiresIn));
            log.info("Obtained MCP service token from Keycloak (expires in {}s)", expiresIn);
            return token;
        } catch (RestClientException e) {
            throw new McpException("Could not obtain an MCP service token from Keycloak: " + e.getMessage(), e);
        }
    }

    public synchronized void invalidate() {
        cachedToken = null;
    }
}
