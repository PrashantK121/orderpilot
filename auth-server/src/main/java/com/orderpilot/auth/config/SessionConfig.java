package com.orderpilot.auth.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.session.data.redis.config.annotation.web.http.EnableRedisIndexedHttpSession;

/**
 * Login sessions in Redis, using the INDEXED repository: sessions can be found by id and by user.
 * OIDC logout needs that (SecurityConfig.sessionRegistry). The plain Redis repository can't do it.
 * 30-minute idle timeout (the default).
 */
@Configuration
@EnableRedisIndexedHttpSession
public class SessionConfig {
}
