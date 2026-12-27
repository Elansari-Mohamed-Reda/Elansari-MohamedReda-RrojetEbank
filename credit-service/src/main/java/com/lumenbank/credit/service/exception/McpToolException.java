package com.lumenbank.credit.service.exception;

/**
 * A business-level tool error returned to an MCP client with isError=true.
 */
public class McpToolException extends RuntimeException {
    public McpToolException(String message) {
        super(message);
    }
}
