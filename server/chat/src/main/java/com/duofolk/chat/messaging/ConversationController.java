package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.dto.NewContextRequest;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/conversations")
public class ConversationController {
    private final ConversationQueries queries;
    private final ContextResets resets;

    public ConversationController(ConversationQueries queries, ContextResets resets) {
        this.queries = queries;
        this.resets = resets;
    }

    @GetMapping
    public ApiResponse<?> list(
            CurrentIdentity identity,
            @RequestParam(required = false) String asAgent,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "50") int limit) {
        return ok(queries.list(ChatActor.from(identity), asAgent, cursor, q, limit));
    }

    @GetMapping("/{conversation}")
    public ApiResponse<?> detail(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @RequestParam(required = false) String asAgent) {
        return ok(queries.detail(ChatActor.from(identity), id(conversation), asAgent));
    }

    @GetMapping("/direct/{peer}")
    public ApiResponse<?> direct(
            CurrentIdentity identity, @PathVariable String peer, @RequestParam(required = false) String asAgent) {
        return ok(queries.direct(ChatActor.from(identity), id(peer), asAgent));
    }

    @GetMapping("/{conversation}/mentions")
    public ApiResponse<?> mentions(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @RequestParam long afterSeq,
            @RequestParam(defaultValue = "50") int limit) {
        return ok(queries.mentions(ChatActor.from(identity), id(conversation), afterSeq, limit));
    }

    @PostMapping("/{conversation}/hide")
    public ApiResponse<?> hide(CurrentIdentity identity, @PathVariable String conversation) {
        queries.hide(ChatActor.from(identity), id(conversation));
        return ok(null);
    }

    @GetMapping("/{conversation}/agent-turns/{turn}/thinking")
    public ApiResponse<?> thinking(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @PathVariable String turn,
            @RequestParam(required = false) String asAgent) {
        return ok(queries.thinking(ChatActor.from(identity), id(conversation), id(turn), asAgent));
    }

    @PostMapping("/{conversation}/new-context")
    public ApiResponse<?> newContext(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @Valid @RequestBody NewContextRequest request) {
        return ok(resets.reset(ChatActor.from(identity), id(conversation), request.clientRequestId()));
    }
}
