package com.orderpilot.agent.chat;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;

import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.orderpilot.agent.chat.ChatDtos.ChatAnswer;
import com.orderpilot.agent.chat.ChatDtos.ChatChunk;
import com.orderpilot.agent.chat.ChatDtos.ChatRequest;
import com.orderpilot.agent.chat.ChatDtos.HistoryMessage;
import com.orderpilot.agent.chat.ChatDtos.SummaryRequest;
import com.orderpilot.agent.chat.ChatDtos.TicketSummary;

import reactor.core.publisher.Flux;

@Validated
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping
    public ChatAnswer chat(@Valid @RequestBody ChatRequest request) {
        return chatService.chat(request.conversationId(), request.message(), request.category(), request.customerId());
    }

    /** Server-Sent Events: each event's data is {"content":"...","sources":[...],"status":"..."}. */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ChatChunk> stream(@Valid @RequestBody ChatRequest request) {
        return chatService.stream(request.conversationId(), request.message(), request.category(), request.customerId());
    }

    @GetMapping("/{conversationId}/history")
    public List<HistoryMessage> history(
            @PathVariable @Pattern(regexp = ChatDtos.UUID_REGEX) String conversationId) {
        return chatService.history(conversationId);
    }

    @PostMapping("/summary")
    public TicketSummary summary(@Valid @RequestBody SummaryRequest request) {
        return chatService.summarize(request.conversationId());
    }
}
