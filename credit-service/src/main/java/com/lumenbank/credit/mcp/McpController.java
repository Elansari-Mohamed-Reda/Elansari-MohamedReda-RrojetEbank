package com.lumenbank.credit.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lumenbank.credit.service.exception.BadRequestException;
import com.lumenbank.credit.service.exception.McpToolException;
import com.lumenbank.credit.service.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP server over Streamable HTTP (JSON-RPC 2.0): initialize, tools/list and tools/call.
 * Protected by Spring Security: only tokens carrying the MCP_BOT realm role are accepted.
 */
@RestController
public class McpController {

    private static final Logger log = LoggerFactory.getLogger(McpController.class);
    private static final String DEFAULT_PROTOCOL_VERSION = "2025-06-18";
    private static final Set<String> SUPPORTED_PROTOCOL_VERSIONS =
            Set.of("2024-11-05", "2025-03-26", "2025-06-18");

    private final ObjectMapper objectMapper;
    private final McpToolService toolService;

    public McpController(ObjectMapper objectMapper, McpToolService toolService) {
        this.objectMapper = objectMapper;
        this.toolService = toolService;
    }

    @PostMapping(value = "/mcp", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> handle(@RequestBody(required = false) String rawBody) {
        JsonNode request;
        try {
            request = objectMapper.readTree(rawBody == null ? "" : rawBody);
        } catch (Exception e) {
            return ResponseEntity.ok(jsonRpcError(null, -32700, "Parse error"));
        }
        if (request == null || !request.isObject()) {
            return ResponseEntity.ok(jsonRpcError(null, -32600, "Invalid Request"));
        }

        JsonNode id = request.get("id");
        boolean notification = id == null || id.isNull();
        JsonNode methodNode = request.get("method");
        if (methodNode == null || !methodNode.isTextual()) {
            return ResponseEntity.ok(jsonRpcError(id, -32600, "Invalid Request: method is required"));
        }
        String method = methodNode.asText();
        JsonNode params = request.path("params");

        if (notification) {
            // notifications/initialized and other JSON-RPC notifications expect no response body.
            return ResponseEntity.status(HttpStatus.ACCEPTED).build();
        }

        return switch (method) {
            case "initialize" -> ResponseEntity.ok(jsonRpcResult(id, initializeResult(params)));
            case "ping" -> ResponseEntity.ok(jsonRpcResult(id, Map.of()));
            case "tools/list" -> ResponseEntity.ok(jsonRpcResult(id, Map.of("tools", toolDefinitions())));
            case "tools/call" -> ResponseEntity.ok(jsonRpcResult(id, callTool(params)));
            default -> ResponseEntity.ok(jsonRpcError(id, -32601, "Method not found: " + method));
        };
    }

    private Map<String, Object> initializeResult(JsonNode params) {
        String requested = params.path("protocolVersion").asText("");
        String version = SUPPORTED_PROTOCOL_VERSIONS.contains(requested) ? requested : DEFAULT_PROTOCOL_VERSION;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", version);
        result.put("capabilities", Map.of("tools", Map.of("listChanged", false)));
        result.put("serverInfo", Map.of("name", "lumen-credit-mcp", "version", "1.0.0"));
        result.put("instructions",
                "Tools for the Lumen E-Bank credit microservice. Link a Telegram chat with a one-time code "
                        + "issued from the authenticated Angular session before submitting or reading requests.");
        return result;
    }

    private Map<String, Object> callTool(JsonNode params) {
        String name = params.path("name").asText("");
        JsonNode arguments = params.path("arguments");
        if (!arguments.isObject()) {
            arguments = objectMapper.createObjectNode();
        }
        try {
            Object structured = dispatchTool(name, arguments);
            String text = objectMapper.writeValueAsString(structured);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("content", List.of(Map.of("type", "text", "text", text)));
            result.put("structuredContent", structured);
            result.put("isError", false);
            return result;
        } catch (McpToolException | BadRequestException | NotFoundException | AccessDeniedException e) {
            return toolError(e.getMessage());
        } catch (Exception e) {
            log.error("Unexpected MCP tool failure for tool={}", name, e);
            return toolError("The credit service could not complete this tool call. Please retry.");
        }
    }

    private Object dispatchTool(String name, JsonNode arguments) {
        return switch (name) {
            case "link_telegram_account" -> toolService.linkTelegramAccount(
                    requiredText(arguments, "code"),
                    requiredText(arguments, "chatId"));
            case "get_linked_client" -> toolService.getLinkedClient(requiredText(arguments, "chatId"));
            case "submit_credit_request" -> toolService.submitCreditRequest(
                    requiredText(arguments, "chatId"),
                    requiredAmount(arguments),
                    requiredDuration(arguments),
                    requiredText(arguments, "idempotencyKey"));
            case "get_credit_request_status" -> toolService.getCreditRequestStatus(
                    requiredText(arguments, "chatId"),
                    requiredText(arguments, "reference"));
            default -> throw new McpToolException("Unknown tool: " + name);
        };
    }

    private Map<String, Object> toolError(String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(Map.of("type", "text", "text", message == null ? "Tool call failed." : message)));
        result.put("isError", true);
        return result;
    }

    private String requiredText(JsonNode arguments, String field) {
        JsonNode node = arguments.get(field);
        if (node == null || node.isNull() || !(node.isTextual() || node.isNumber())) {
            throw new McpToolException(field + " is required.");
        }
        String value = node.asText().trim();
        if (value.isEmpty()) {
            throw new McpToolException(field + " is required.");
        }
        return value;
    }

    private BigDecimal requiredAmount(JsonNode arguments) {
        JsonNode node = arguments.get("amount");
        if (node == null || node.isNull()) {
            throw new McpToolException("amount is required.");
        }
        try {
            if (node.isNumber()) {
                return node.decimalValue();
            }
            String text = node.asText().trim();
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            throw new McpToolException("amount must be a valid number.");
        }
    }

    private Integer requiredDuration(JsonNode arguments) {
        JsonNode node = arguments.get("durationMonths");
        if (node == null || node.isNull()) {
            throw new McpToolException("durationMonths is required.");
        }
        try {
            if (node.isNumber()) {
                if (node.decimalValue().stripTrailingZeros().scale() > 0) {
                    throw new McpToolException("durationMonths must be a whole number of months.");
                }
                return node.intValue();
            }
            return Integer.parseInt(node.asText().trim());
        } catch (NumberFormatException e) {
            throw new McpToolException("durationMonths must be a whole number of months.");
        }
    }

    private Map<String, Object> jsonRpcResult(JsonNode id, Object result) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("result", result);
        return response;
    }

    private Map<String, Object> jsonRpcError(JsonNode id, int code, String message) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("error", Map.of("code", code, "message", message));
        return response;
    }

    private List<Map<String, Object>> toolDefinitions() {
        List<Map<String, Object>> tools = new ArrayList<>();

        tools.add(tool("link_telegram_account",
                "Bind a Telegram chat to the E-Bank client who generated the one-time link code from the authenticated Angular session. "
                        + "The code is single-use and expires after ten minutes.",
                schema(
                        Map.of(
                                "code", Map.of("type", "string", "description", "One-time link code generated in Lumen E-Bank"),
                                "chatId", Map.of("type", "string", "description", "Telegram chat identifier")),
                        List.of("code", "chatId"))));

        tools.add(tool("get_linked_client",
                "Return whether a Telegram chat is linked to an E-Bank client and, if so, the linked client username.",
                schema(
                        Map.of(
                                "chatId", Map.of("type", "string", "description", "Telegram chat identifier")),
                        List.of("chatId"))));

        Map<String, Object> submitProps = new LinkedHashMap<>();
        submitProps.put("chatId", Map.of("type", "string", "description", "Telegram chat identifier"));
        submitProps.put("amount", Map.of("type", "number", "minimum", 1000, "maximum", 500000,
                "description", "Requested amount in MAD"));
        submitProps.put("durationMonths", Map.of("type", "integer", "minimum", 6, "maximum", 84,
                "description", "Reimbursement duration in months"));
        submitProps.put("idempotencyKey", Map.of("type", "string",
                "description", "Stable key for this confirmed conversation turn so retries do not duplicate the request"));
        tools.add(tool("submit_credit_request",
                "Submit a confirmed credit request on the Telegram channel for the client linked to the chat. "
                        + "The credit microservice validates the identity link, amount, duration, persists the request and emits a Kafka creation event.",
                schema(submitProps, List.of("chatId", "amount", "durationMonths", "idempotencyKey"))));

        tools.add(tool("get_credit_request_status",
                "Read the current status and advisor decision of a credit request owned by the client linked to this Telegram chat.",
                schema(
                        Map.of(
                                "chatId", Map.of("type", "string", "description", "Telegram chat identifier"),
                                "reference", Map.of("type", "string", "description", "Credit request reference, e.g. LB-CR-7K4M2Q")),
                        List.of("chatId", "reference"))));

        return tools;
    }

    private Map<String, Object> tool(String name, String description, Map<String, Object> inputSchema) {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", description);
        tool.put("inputSchema", inputSchema);
        return tool;
    }

    private Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }
}
