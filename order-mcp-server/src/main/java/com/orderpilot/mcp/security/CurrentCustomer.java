package com.orderpilot.mcp.security;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Who is calling, taken from the access token (the "sub" claim = username = customer id).
 * Never from a tool parameter: the model cannot ask for someone else's orders.
 */
public final class CurrentCustomer {

    private CurrentCustomer() {
    }

    public static String id() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwt && jwt.getName() != null) {
            return jwt.getName();
        }
        throw new AccessDeniedException("No signed-in customer");
    }
}
