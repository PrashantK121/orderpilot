package com.orderpilot.auth.config;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.provisioning.JdbcUserDetailsManager;
import org.springframework.stereotype.Component;

/**
 * Registers the OAuth clients and demo users on startup.
 * Clients are upserted (config changes apply on restart); users are only created if missing.
 * Several pods may start at once, so a duplicate-key error just means another pod won the race.
 */
@Component
public class SeedData implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SeedData.class);

    public static final String SPA_CLIENT = "orderpilot-spa";
    public static final String AGENT_CLIENT = "orderpilot-agent";

    private final RegisteredClientRepository clients;
    private final JdbcUserDetailsManager users;
    private final PasswordEncoder encoder;
    private final AuthProperties props;

    public SeedData(RegisteredClientRepository clients, JdbcUserDetailsManager users,
                    PasswordEncoder encoder, AuthProperties props) {
        this.clients = clients;
        this.users = users;
        this.encoder = encoder;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        save(spaClient());
        save(agentClient());
        createUser("ravi", "CUSTOMER");
        createUser("priya", "CUSTOMER");
        createUser("admin", "ADMIN");
    }

    /** Angular: public client (no secret), Authorization Code + PKCE, no consent screen (first-party app). */
    private RegisteredClient spaClient() {
        return RegisteredClient.withId(SPA_CLIENT)
                .clientId(SPA_CLIENT)
                .clientName("OrderPilot web app")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUris(uris -> uris.addAll(props.spa().redirectUris()))
                .postLogoutRedirectUris(uris -> uris.addAll(props.spa().redirectUris()))
                .scope(OidcScopes.OPENID)
                .scope(OidcScopes.PROFILE)
                .scope("orders.read")
                .scope("orders.write")
                .scope("documents.write")
                .scope("returns.approve")   // Phase 6: staff approvals (APIs also require the ADMIN role)
                .clientSettings(ClientSettings.builder()
                        .requireProofKey(true)
                        .requireAuthorizationConsent(false)
                        .build())
                .tokenSettings(TokenSettings.builder()
                        .accessTokenTimeToLive(Duration.ofMinutes(30))
                        .build())
                .build();
    }

    /** agent-service itself (no user): may only discover MCP tools, not call them. */
    private RegisteredClient agentClient() {
        return RegisteredClient.withId(AGENT_CLIENT)
                .clientId(AGENT_CLIENT)
                .clientName("OrderPilot agent service")
                .clientSecret(encoder.encode(props.agent().clientSecret()))
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope("mcp.discover")
                .tokenSettings(TokenSettings.builder()
                        .accessTokenTimeToLive(Duration.ofMinutes(10))
                        .build())
                .build();
    }

    private void save(RegisteredClient client) {
        try {
            clients.save(client);
        } catch (DuplicateKeyException e) {
            log.info("Client {} was registered by another instance", client.getClientId());
        }
    }

    private void createUser(String username, String role) {
        if (users.userExists(username)) {
            return;
        }
        try {
            users.createUser(User.withUsername(username)
                    .password(encoder.encode(props.demoPassword()))
                    .roles(role)
                    .build());
            log.info("Created demo user {} ({})", username, role);
        } catch (DuplicateKeyException e) {
            log.info("User {} was created by another instance", username);
        }
    }
}
