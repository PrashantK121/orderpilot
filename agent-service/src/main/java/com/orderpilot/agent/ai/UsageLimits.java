package com.orderpilot.agent.ai;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Per-user limits in Redis, shared by all pods:
 *   - messages per minute (fixed one-minute window: INCR + EXPIRE)
 *   - tokens per day (UTC), counted by UsageAdvisor after each model call
 * If Redis is down the check lets the message through (fail open) rather than block every user.
 */
@Component
public class UsageLimits {

    private static final Logger log = LoggerFactory.getLogger(UsageLimits.class);

    private final StringRedisTemplate redis;
    private final LimitProperties limits;
    private final MeterRegistry meters;

    public UsageLimits(StringRedisTemplate redis, LimitProperties limits, MeterRegistry meters) {
        this.redis = redis;
        this.limits = limits;
        this.meters = meters;
    }

    /** Before each chat message. Throws 429 when a limit is reached. */
    public void checkMessage(String user) {
        long used;
        Long count;
        try {
            String minuteKey = "limit:messages:" + user + ":" + Instant.now().getEpochSecond() / 60;
            count = redis.opsForValue().increment(minuteKey);
            if (count != null && count == 1) {
                redis.expire(minuteKey, Duration.ofMinutes(2));
            }
            used = tokensToday(user);
        } catch (DataAccessException e) {
            log.warn("Rate limit check skipped (Redis unavailable): {}", e.toString());
            return;
        }
        if (count != null && count > limits.messagesPerMinute()) {
            meters.counter("orderpilot.limit.rejections", "reason", "rate").increment();
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "You're sending messages too quickly. Please wait a minute and try again.");
        }
        if (used >= limits.dailyTokens()) {
            meters.counter("orderpilot.limit.rejections", "reason", "daily_budget").increment();
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "You've reached today's usage limit. Please try again tomorrow.");
        }
    }

    public void addTokens(String user, long tokens) {
        if (tokens <= 0) {
            return;
        }
        try {
            String key = dayKey(user);
            redis.opsForValue().increment(key, tokens);
            redis.expire(key, Duration.ofDays(2));
        } catch (DataAccessException e) {
            log.warn("Could not record {} tokens for {}: {}", tokens, user, e.toString());
        }
    }

    public long tokensToday(String user) {
        String value = redis.opsForValue().get(dayKey(user));
        return value == null ? 0 : Long.parseLong(value);
    }

    private static String dayKey(String user) {
        return "usage:tokens:" + user + ":" + LocalDate.now(ZoneOffset.UTC);
    }
}
