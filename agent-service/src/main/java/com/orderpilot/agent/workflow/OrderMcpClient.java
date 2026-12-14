package com.orderpilot.agent.workflow;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;

import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import com.orderpilot.agent.security.McpCallerToken;
import com.orderpilot.agent.workflow.WorkflowModels.ReturnDecisionResult;
import com.orderpilot.agent.workflow.WorkflowModels.ReturnPreview;
import com.orderpilot.agent.workflow.WorkflowModels.ReturnReason;
import com.orderpilot.agent.workflow.WorkflowModels.ReturnRequestResult;

/**
 * The workflow calls MCP tools directly from code (no LLM deciding): same MCP server, same
 * security. Each call carries the token of the person acting (customer, or staff for approvals),
 * so the MCP server still checks scopes, roles and order ownership.
 */
@Component
public class OrderMcpClient {

    private final McpSyncClient client;
    private final JsonMapper json;

    public OrderMcpClient(List<McpSyncClient> clients, JsonMapper json) {
        // One MCP connection is configured ("orders")
        this.client = clients.getFirst();
        this.json = json;
    }

    public ReturnPreview previewReturn(String token, String orderNumber, ReturnReason reason) {
        return call(token, "preview_return",
                Map.of("orderNumber", orderNumber, "reason", reason.name()),
                ReturnPreview.class);
    }

    public ReturnRequestResult createReturn(String token, String orderNumber, ReturnReason reason,
                                            BigDecimal acceptedDeductionInr) {
        Map<String, Object> args = new HashMap<>();
        args.put("orderNumber", orderNumber);
        args.put("reason", reason.name());
        args.put("acceptedDeductionInr", acceptedDeductionInr == null ? BigDecimal.ZERO : acceptedDeductionInr);
        return call(token, "create_return_request", args, ReturnRequestResult.class);
    }

    public ReturnDecisionResult decideReturn(String token, String orderNumber, boolean approve, String note) {
        Map<String, Object> args = new HashMap<>();
        args.put("orderNumber", orderNumber);
        args.put("approve", approve);
        args.put("note", note == null ? "" : note);
        return call(token, "admin_decide_return", args, ReturnDecisionResult.class);
    }

    private <T> T call(String token, String tool, Map<String, Object> args, Class<T> type) {
        McpSchema.CallToolResult result = McpCallerToken.callAs(token,
                () -> client.callTool(new McpSchema.CallToolRequest(tool, args)));
        String text = result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .findFirst()
                .orElse("");
        if (Boolean.TRUE.equals(result.isError())) {
            // e.g. access denied (missing scope/role) or a validation error
            throw new IllegalStateException(tool + " failed: " + text);
        }
        return json.readValue(text, type);
    }
}
