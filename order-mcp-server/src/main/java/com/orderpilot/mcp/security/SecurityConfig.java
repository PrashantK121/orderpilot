package com.orderpilot.mcp.security;

import java.util.Collection;
import java.util.stream.Stream;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * The MCP server is an OAuth2 resource server.
 * - HTTP level: /mcp needs any valid token (users, and agent-service's own token for tool discovery)
 * - Tool level: @PreAuthorize checks the scope per tool, and the tool checks the order belongs to the caller
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .authorizeHttpRequests(authorize -> authorize
                        // Internal only (no host port; reached through the cluster network). Locked down in Phase 10.
                        .requestMatchers("/actuator/**", "/error").permitAll()
                        .requestMatchers("/mcp", "/mcp/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Token-based API, no browser cookies: CSRF protection not needed
                .csrf(AbstractHttpConfigurer::disable);
        return http.build();
    }

    /** Authorities = SCOPE_xxx from "scope" + ROLE_xxx from the "roles" claim. */
    static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        JwtGrantedAuthoritiesConverter roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("roles");
        roles.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> all = Stream.concat(
                    scopes.convert(jwt).stream(), roles.convert(jwt).stream()).toList();
            return all;
        });
        return converter;
    }
}
