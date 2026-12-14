package com.orderpilot.auth.config;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** app.auth.* from application.yml. */
@ConfigurationProperties("app.auth")
public record AuthProperties(
        String issuer,
        String keyId,
        String privateKey,
        String publicKey,
        Spa spa,
        Agent agent,
        String demoPassword) {

    public record Spa(List<String> redirectUris, List<String> allowedOrigins) {
    }

    public record Agent(String clientSecret) {
    }
}
