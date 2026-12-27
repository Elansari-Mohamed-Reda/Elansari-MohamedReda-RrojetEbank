package com.lumenbank.bot.mcp;

import com.fasterxml.jackson.databind.JsonNode;

public record McpResult(boolean error, String text, JsonNode structured) {

    public String structuredText(String field) {
        if (structured == null || structured.isNull()) {
            return null;
        }
        JsonNode node = structured.get(field);
        return node == null || node.isNull() ? null : node.asText();
    }

    public boolean structuredBoolean(String field) {
        return structured != null && structured.path(field).asBoolean(false);
    }
}
