package com.orderpilot.agent.security;

import java.util.function.Supplier;

/**
 * The signed-in user's access token, available only while one MCP tool call runs.
 *
 * Why a ThreadLocal: a tool call is synchronous on one thread (ToolActivity -> MCP client -> HTTP).
 * The MCP client reads this through its transportContextProvider, on that same thread,
 * and the request customizer then puts it in the Authorization header.
 */
public final class McpCallerToken {

    private static final ThreadLocal<String> TOKEN = new ThreadLocal<>();

    private McpCallerToken() {
    }

    public static <T> T callAs(String token, Supplier<T> call) {
        TOKEN.set(token);
        try {
            return call.get();
        } finally {
            TOKEN.remove();   // threads are pooled: never leak a token to the next task
        }
    }

    public static String current() {
        return TOKEN.get();
    }
}
