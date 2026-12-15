package com.orderpilot.agent.security;

import java.util.HashMap;
import java.util.Map;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;
import io.modelcontextprotocol.common.McpTransportContext;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

import org.springframework.beans.factory.ObjectProvider;

import org.springframework.ai.mcp.customizer.McpClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;

/**
 * Adds an access token to every request from the MCP client to order-mcp-server.
 *
 *   tool call for a user  -> that user's token (relayed): the MCP server sees the real customer,
 *                            checks scopes and that the order is theirs
 *   no user (startup: initialize, tools/list) -> agent-service's own client-credentials token,
 *                            which can discover tools but cannot call them (no orders.* scope)
 */
@Configuration
public class McpAuthConfig {

    static final String SERVICE_REGISTRATION = "orderpilot-agent";
    private static final String USER_TOKEN = "orderpilot.userToken";
    private static final String TRACE_HEADERS = "orderpilot.traceHeaders";

    /**
     * Captures, on the calling thread (before the MCP client goes async):
     * - the user's token
     * - the current trace (Phase 7b), so the MCP server's spans join the same trace in Zipkin
     *   (the MCP client's JDK HttpClient is not instrumented automatically)
     */
    @Bean
    McpClientCustomizer<McpClient.SyncSpec> mcpCallerContext(ObjectProvider<Tracer> tracer,
                                                             ObjectProvider<Propagator> propagator) {
        return (name, spec) -> spec.transportContextProvider(() -> {
            Map<String, Object> values = new HashMap<>();
            String token = McpCallerToken.current();
            if (token != null) {
                values.put(USER_TOKEN, token);
            }
            Tracer t = tracer.getIfAvailable();
            Propagator p = propagator.getIfAvailable();
            if (t != null && p != null && t.currentTraceContext().context() != null) {
                TraceContext current = t.currentTraceContext().context();
                Map<String, String> headers = new HashMap<>();
                p.inject(current, headers, Map::put);
                values.put(TRACE_HEADERS, headers);
            }
            return values.isEmpty() ? McpTransportContext.EMPTY : McpTransportContext.create(values);
        });
    }

    /**
     * Sets the Authorization header on each HTTP request of the MCP client.
     * Spring AI 2.0 no longer applies a plain McpSyncHttpClientRequestCustomizer bean:
     * it has to be registered on the Streamable HTTP transport builder.
     */
    @Bean
    McpClientCustomizer<HttpClientStreamableHttpTransport.Builder> mcpBearerToken(
            OAuth2AuthorizedClientManager serviceClientManager) {
        McpSyncHttpClientRequestCustomizer addToken = (builder, method, endpoint, body, context) -> {
            Object userToken = context.get(USER_TOKEN);
            String token = userToken != null ? userToken.toString() : serviceToken(serviceClientManager);
            builder.header("Authorization", "Bearer " + token);
            if (context.get(TRACE_HEADERS) instanceof Map<?, ?> trace) {
                trace.forEach((k, v) -> builder.header(String.valueOf(k), String.valueOf(v)));
            }
        };
        return (name, transport) -> transport.httpRequestCustomizer(addToken);
    }

    /** Client-credentials tokens outside any web request; cached until shortly before they expire. */
    @Bean
    OAuth2AuthorizedClientManager serviceClientManager(ClientRegistrationRepository registrations,
                                                       OAuth2AuthorizedClientService authorizedClients) {
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials()
                .build());
        return manager;
    }

    private static String serviceToken(OAuth2AuthorizedClientManager manager) {
        OAuth2AuthorizedClient client = manager.authorize(OAuth2AuthorizeRequest
                .withClientRegistrationId(SERVICE_REGISTRATION)
                .principal(SERVICE_REGISTRATION)
                .build());
        if (client == null) {
            throw new IllegalStateException("Could not get a token for " + SERVICE_REGISTRATION);
        }
        return client.getAccessToken().getTokenValue();
    }
}
