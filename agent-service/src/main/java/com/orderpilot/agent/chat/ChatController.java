package com.orderpilot.agent.chat;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;

import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.orderpilot.agent.ai.UsageLimits;
import com.orderpilot.agent.chat.ChatDtos.ChatAnswer;
import com.orderpilot.agent.chat.ChatDtos.ChatChunk;
import com.orderpilot.agent.chat.ChatDtos.ChatRequest;
import com.orderpilot.agent.chat.ChatDtos.HistoryMessage;
import com.orderpilot.agent.chat.ChatDtos.SummaryRequest;
import com.orderpilot.agent.chat.ChatDtos.TicketSummary;

import reactor.core.publisher.Flux;

/** The caller always comes from the validated access token (@AuthenticationPrincipal), never from the body. */
@Validated
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;
    private final ConversationRepository conversations;
    private final UsageLimits limits;

    public ChatController(ChatService chatService, ConversationRepository conversations, UsageLimits limits) {
        this.chatService = chatService;
        this.conversations = conversations;
        this.limits = limits;
    }

    @PostMapping
    public ChatAnswer chat(@Valid @RequestBody ChatRequest request, @AuthenticationPrincipal Jwt jwt) {
        Caller caller = Caller.of(jwt);
        limits.checkMessage(caller.customerId());   // 429 when over the per-minute or daily limit
        conversations.claimOrVerify(request.conversationId(), caller.customerId());
        return chatService.chat(caller, request.conversationId(), request.message(), request.category());
    }

    /** Server-Sent Events: each event's data is {"content":"...","sources":[...],"status":"..."}. */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ChatChunk> stream(@Valid @RequestBody ChatRequest request, @AuthenticationPrincipal Jwt jwt) {
        Caller caller = Caller.of(jwt);
        limits.checkMessage(caller.customerId());   // 429 when over the per-minute or daily limit
        conversations.claimOrVerify(request.conversationId(), caller.customerId());
        return chatService.stream(caller, request.conversationId(), request.message(), request.category());
    }

    @GetMapping("/{conversationId}/history")
    public List<HistoryMessage> history(
            @PathVariable @Pattern(regexp = ChatDtos.UUID_REGEX) String conversationId,
            @AuthenticationPrincipal Jwt jwt) {
        conversations.verify(conversationId, jwt.getSubject());
        return chatService.history(conversationId);
    }

    @PostMapping("/summary")
    public TicketSummary summary(@Valid @RequestBody SummaryRequest request, @AuthenticationPrincipal Jwt jwt) {
        conversations.verify(request.conversationId(), jwt.getSubject());
        return chatService.summarize(request.conversationId());
    }
}
