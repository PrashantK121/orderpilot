package com.orderpilot.agent.tools;

import java.time.LocalDate;
import java.time.ZoneId;

import org.springframework.ai.tool.annotation.Tool;

/**
 * A LOCAL tool (runs inside agent-service), next to the REMOTE tools from the MCP server.
 * The model needs today's date to reason about return windows ("delivered 10 days ago").
 */
public class DateTimeTools {

    private static final ZoneId STORE_ZONE = ZoneId.of("Asia/Kolkata");

    @Tool(name = "get_current_date",
            description = "Get today's date in the store's time zone (Asia/Kolkata), format yyyy-MM-dd")
    public String getCurrentDate() {
        return LocalDate.now(STORE_ZONE).toString();
    }
}
