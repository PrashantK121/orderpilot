package com.orderpilot.agent.chat;

import org.springframework.security.oauth2.jwt.Jwt;

/**
 * The signed-in user, from the validated access token.
 * customerId = the token's subject (username); accessToken is relayed to the MCP server for tool calls.
 */
public record Caller(String customerId, String accessToken) {

    public static Caller of(Jwt jwt) {
        return new Caller(jwt.getSubject(), jwt.getTokenValue());
    }
}
