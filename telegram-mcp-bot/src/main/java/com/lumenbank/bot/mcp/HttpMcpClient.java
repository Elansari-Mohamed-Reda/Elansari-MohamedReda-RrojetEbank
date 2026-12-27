package com.lumenbank.bot.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minimal MCP client over Streamable HTTP: performs the initialize handshake once and calls
 * tools/call using the MCP_BOT service account token. Accepts JSON or SSE framed responses.
 */
@Component
public class HttpMcpClient implements McpClient {

    private static final Logger log = LoggerFactory.getLogger(HttpMcpClient.class);
    private static final String PROTOCOL_VERSION = "2025-06-18";

    private final RestClient restClient;
    private final KeycloakTokenProvider tokenProvider;
    private final ObjectMapper objectMapper;
    private final String mcpUrl;
    private final AtomicLong requestIds = new AtomicLong(1);
    private volatile boolean initialized;

    public HttpMcpClient(RestClient.Builder builder,
                         KeycloakTokenProvider tokenProvider,
                         ObjectMapper objectMapper,
                         @Value("${lumen.mcp.url}") String mcpUrl) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(3000);
        requestFactory.setReadTimeout(12000);
        this.restClient = builder.requestFactory(requestFactory).build();
        this.tokenProvider = tokenProvider;
        this.objectMapper = objectMapper;
        this.mcpUrl = mcpUrl;
    }

    @Override
    public McpResult callTool(String name, Map<String, Object> arguments) {
        ensureInitialized();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", name);
        params.put("arguments", arguments == null ? Map.of() : arguments);
        JsonNode result = rpc("tools/call", params);

        boolean error = result.path("isError").asBoolean(false);
        String text = result.path("content").path(0).path("text").asText("");
        JsonNode structured = result.get("structuredContent");
        if ((text == null || text.isBlank()) && structured != null && !structured.isNull()) {
            text = structured.toString();
        }
        log.info("MCP tools/call tool={} isError={}", name, error);
        return new McpResult(error, text, structured);
    }

    private void ensureInitialized() {
        if (initialized) {
            return;
        }
        synchronized (this) {
            if (initialized) {
                return;
            }
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("protocolVersion", PROTOCOL_VERSION);
            params.put("capabilities", Map.of());
            params.put("clientInfo", Map.of("name", "lumen-telegram-bot", "version", "1.0.0"));
            JsonNode result = rpc("initialize", params);
            log.info("MCP session initialized server={} protocol={}",
                    result.path("serverInfo").path("name").asText("unknown"),
                    result.path("protocolVersion").asText("unknown"));
            initialized = true;
        }
    }

    private JsonNode rpc(String method, Object params) {
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = tokenProvider.getToken();
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("jsonrpc", "2.0");
            request.put("id", requestIds.getAndIncrement());
            request.put("method", method);
            request.put("params", params);
            String payload;
            try {
                payload = objectMapper.writeValueAsString(request);
            } catch (Exception e) {
                throw new McpException("Could not serialize MCP request.", e);
            }
            try {
                ResponseEntity<String> response = restClient.post()
                        .uri(mcpUrl)
                        .headers(headers -> {
                            headers.setBearerAuth(token);
                            headers.setContentType(MediaType.APPLICATION_JSON);
                            headers.setAccept(List.of(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM));
                        })
                        .body(payload)
                        .retrieve()
                        .toEntity(String.class);
                JsonNode root = parseBody(response.getBody());
                if (root.has("error")) {
                    String message = root.path("error").path("message").asText("unknown MCP error");
                    throw new McpException("MCP server error: " + message);
                }
                return root.path("result");
            } catch (RestClientResponseException e) {
                int status = e.getStatusCode().value();
                if ((status == 401 || status == 403) && attempt == 0) {
                    tokenProvider.invalidate();
                    continue;
                }
                throw new McpException("MCP server rejected the call (HTTP " + status + ").");
            } catch (RestClientException e) {
                throw new McpException("Cannot reach the credit MCP service.", e);
            }
        }
        throw new McpException("MCP call was not authorized after refreshing the service token.");
    }

    private JsonNode parseBody(String body) {
        if (body == null || body.isBlank()) {
            throw new McpException("MCP server returned an empty response.");
        }
        String trimmed = body.trim();
        String json = trimmed;
        if (trimmed.startsWith("event:") || trimmed.startsWith("data:")) {
            StringBuilder data = new StringBuilder();
            for (String line : trimmed.split("\\r?\\n")) {
                if (line.startsWith("data:")) {
                    if (!data.isEmpty()) {
                        data.append('\n');
                    }
                    data.append(line.substring("data:".length()).trim());
                }
            }
            json = data.toString().trim();
            if (json.isEmpty()) {
                throw new McpException("MCP SSE response contained no data event.");
            }
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            throw new McpException("MCP server returned a response that is not valid JSON.", e);
        }
    }
}
