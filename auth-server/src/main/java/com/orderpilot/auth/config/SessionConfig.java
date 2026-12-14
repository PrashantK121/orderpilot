package com.orderpilot.auth.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.session.data.redis.config.annotation.web.http.EnableRedisIndexedHttpSession;

/** Login sessions in Redis, indexed so OIDC logout can find them. 30-minute idle timeout. */
@Configuration
@EnableRedisIndexedHttpSession
public class SessionConfig {
}