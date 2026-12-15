package com.orderpilot.agent.security;

import java.util.Collection;
import java.util.stream.Stream;

import jakarta.servlet.DispatcherType;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

/**
 * agent-service is an OAuth2 resource server: every /api call needs the user's access token.
 * Stateless: no HTTP session, the token is checked on every request (any pod can serve it).
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .authorizeHttpRequests(authorize -> authorize
                        // The SSE answer continues on an async dispatch; the request was already authorized
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        // prometheus: scraped inside the cluster network; nginx blocks /actuator from outside
                        .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus", "/error").permitAll()
                        // Knowledge base: the app must have the scope AND the user must be an admin
                        .requestMatchers("/api/documents/**").access(adminWithScope("documents.write"))
                        // Staff approvals (human in the loop): ADMIN role AND returns.approve scope
                        .requestMatchers("/api/approvals/**").access(adminWithScope("returns.approve"))
                        // Chat and the customer's own Confirm/Cancel (ownership checked in the workflow)
                        .requestMatchers("/api/chat/**", "/api/refunds/**", "/api/notifications/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Bearer tokens, no cookies: CSRF protection not needed
                .csrf(AbstractHttpConfigurer::disable);
        return http.build();
    }

    private static org.springframework.security.authorization.AuthorizationManager<RequestAuthorizationContext>
            adminWithScope(String scope) {
        return AuthorizationManagers.allOf(
                AuthorityAuthorizationManager.<RequestAuthorizationContext>hasRole("ADMIN"),
                AuthorityAuthorizationManager.<RequestAuthorizationContext>hasAuthority("SCOPE_" + scope));
    }

    /** Authorities = SCOPE_xxx from "scope" + ROLE_xxx from the "roles" claim added by auth-server. */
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
