package com.lumenbank.bot.mcp;

import java.util.Map;

public interface McpClient {

    McpResult callTool(String name, Map<String, Object> arguments);
}
