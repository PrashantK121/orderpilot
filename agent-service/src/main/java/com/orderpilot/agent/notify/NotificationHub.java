package com.orderpilot.agent.notify;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import tools.jackson.databind.json.JsonMapper;

/**
 * Real-time notifications that work with many pods.
 *
 *   browser ──SSE──> pod A        (keeps the open connection for that user)
 *   staff approves on pod B ──> Redis pub/sub ──> EVERY pod ──> each pod pushes to the users
 *                                                                 connected to it
 *
 * The only per-pod state is the open connections themselves. If a pod dies, the browser
 * reconnects to another pod; nothing is lost because the message is also saved in chat memory.
 */
@Component
public class NotificationHub implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationHub.class);

    public static final String CHANNEL = "orderpilot:notifications";

    /** Connections are closed after this; the browser simply reconnects. */
    private static final long CONNECTION_TIMEOUT = Duration.ofMinutes(30).toMillis();

    private final Map<String, Set<SseEmitter>> connections = new ConcurrentHashMap<>();
    private final StringRedisTemplate redis;
    private final JsonMapper json;

    public NotificationHub(StringRedisTemplate redis, JsonMapper json) {
        this.redis = redis;
        this.json = json;
    }

    /** A browser tab opens its notification stream. */
    public SseEmitter connect(String customerId) {
        SseEmitter emitter = new SseEmitter(CONNECTION_TIMEOUT);
        connections.computeIfAbsent(customerId, k -> ConcurrentHashMap.newKeySet()).add(emitter);
        Runnable remove = () -> remove(customerId, emitter);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(e -> remove.run());
        send(customerId, emitter, SseEmitter.event().comment("connected"));
        return emitter;
    }

    /** Called on any pod: Redis delivers it to all pods, including this one. */
    public void publish(Notification notification) {
        try {
            redis.convertAndSend(CHANNEL, json.writeValueAsString(notification));
        } catch (RuntimeException e) {
            // Never fail the business action because of a notification; the message is in chat memory anyway
            log.warn("Could not publish notification for {}: {}", notification.customerId(), e.toString());
        }
    }

    /** Redis subscriber: push to this pod's connections for that user (if any). */
    @Override
    public void onMessage(Message message, byte[] pattern) {
        Notification notification = json.readValue(message.getBody(), Notification.class);
        Set<SseEmitter> emitters = connections.get(notification.customerId());
        if (emitters == null || emitters.isEmpty()) {
            return;   // the user is connected to another pod, or not online
        }
        String data = json.writeValueAsString(notification);
        emitters.forEach(e -> send(notification.customerId(), e, SseEmitter.event().name("notification").data(data)));
        log.info("Pushed {} to {} connection(s) of {}", notification.type(), emitters.size(), notification.customerId());
    }

    /** Keeps idle connections open through nginx and load balancers (they close silent connections). */
    @Scheduled(fixedDelay = 25_000)
    void heartbeat() {
        connections.forEach((customer, emitters) ->
                emitters.forEach(e -> send(customer, e, SseEmitter.event().comment("ping"))));
    }

    private void send(String customerId, SseEmitter emitter, SseEmitter.SseEventBuilder event) {
        try {
            emitter.send(event);
        } catch (IOException | IllegalStateException e) {
            remove(customerId, emitter);   // tab closed
        }
    }

    private void remove(String customerId, SseEmitter emitter) {
        connections.computeIfPresent(customerId, (k, set) -> {
            set.remove(emitter);
            return set.isEmpty() ? null : set;
        });
    }
}
