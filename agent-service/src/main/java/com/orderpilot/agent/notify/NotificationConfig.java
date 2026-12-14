package com.orderpilot.agent.notify;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling   // heartbeat on this pod's own connections (not a cluster job, so no ShedLock)
public class NotificationConfig {

    /** Every pod subscribes to the notifications channel. */
    @Bean
    RedisMessageListenerContainer notificationListener(RedisConnectionFactory connectionFactory, NotificationHub hub) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(hub, new ChannelTopic(NotificationHub.CHANNEL));
        return container;
    }
}
