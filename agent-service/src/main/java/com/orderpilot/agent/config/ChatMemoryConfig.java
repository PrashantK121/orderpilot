package com.orderpilot.agent.config;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.repository.jdbc.JdbcChatMemoryRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.orderpilot.agent.memory.MemoryProperties;
import com.orderpilot.agent.memory.SummarizingChatMemory;

/**
 * Chat memory in Postgres (JDBC repository); no state in the pod.
 * Phase 7b: older messages are summarized instead of dropped (see SummarizingChatMemory).
 */
@Configuration
public class ChatMemoryConfig {

    @Bean
    public ChatMemory chatMemory(JdbcChatMemoryRepository repository,
                                 @Qualifier("smallChatClient") ChatClient smallChatClient,
                                 MemoryProperties props, MeterRegistry meters) {
        return new SummarizingChatMemory(repository, smallChatClient, props, meters);
    }
}
