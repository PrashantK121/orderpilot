package com.orderpilot.agent.tools;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/**
 * Lets the UI show "Checking order status…" while a tool runs.
 *
 * How: every tool callback is wrapped. The wrapper looks for a listener in the request's ToolContext,
 * tells it which tool is starting, then calls the real tool WITHOUT the listener in the context
 * (Spring AI would otherwise send every ToolContext entry to the MCP server as request metadata).
 */
public final class ToolActivity {

    /** ToolContext key for the per-request listener. */
    public static final String LISTENER_KEY = "orderpilot.toolListener";

    private ToolActivity() {
    }

    public static ToolCallback[] observe(ToolCallback[] callbacks) {
        ToolCallback[] wrapped = new ToolCallback[callbacks.length];
        for (int i = 0; i < callbacks.length; i++) {
            wrapped[i] = new ObservedToolCallback(callbacks[i]);
        }
        return wrapped;
    }

    /** Friendly status text per tool name. */
    public static String label(String toolName) {
        if (toolName.endsWith("get_order_status")) return "Checking the order…";
        if (toolName.endsWith("list_customer_orders")) return "Looking up your orders…";
        if (toolName.endsWith("preview_return")) return "Checking return eligibility…";
        if (toolName.endsWith("create_return_request")) return "Creating the return request…";
        if (toolName.endsWith("get_current_date")) return "Checking today's date…";
        return "Using " + toolName + "…";
    }

    private record ObservedToolCallback(ToolCallback delegate) implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            return delegate.call(toolInput);
        }

        @Override
        @SuppressWarnings("unchecked")
        public String call(String toolInput, ToolContext toolContext) {
            if (toolContext == null) {
                return delegate.call(toolInput);
            }
            Map<String, Object> context = new HashMap<>(toolContext.getContext());
            Object listener = context.remove(LISTENER_KEY);
            if (listener instanceof Consumer<?> consumer) {
                ((Consumer<String>) consumer).accept(getToolDefinition().name());
            }
            return delegate.call(toolInput, new ToolContext(context));
        }
    }
}
