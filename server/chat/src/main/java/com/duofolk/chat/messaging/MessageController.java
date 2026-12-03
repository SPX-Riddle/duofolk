package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.dto.ReactionRequest;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/conversations/{conversation}/messages")
public class MessageController {
    private final MessageService messages;
    private final ConversationQueries queries;
    private final MessageReactions reactions;

    public MessageController(MessageService messages, ConversationQueries queries, MessageReactions reactions) {
        this.messages = messages;
        this.queries = queries;
        this.reactions = reactions;
    }

    @PostMapping
    public ApiResponse<?> send(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @Valid @RequestBody SendMessageRequest request) {
        var result = messages.send(ChatActor.from(identity), id(conversation), request, true);
        return ok(map("messageId", Long.toString(result.messageId())));
    }

    @GetMapping
    public ApiResponse<?> history(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @RequestParam(required = false) String asAgent,
            @RequestParam(required = false) Long afterSeq,
            @RequestParam(required = false) Long beforeSeq,
            @RequestParam(defaultValue = "50") int limit) {
        return ok(queries.history(ChatActor.from(identity), id(conversation), asAgent, afterSeq, beforeSeq, limit));
    }

    @PostMapping("/{message}/recall")
    public ApiResponse<?> recall(
            CurrentIdentity identity, @PathVariable String conversation, @PathVariable String message) {
        messages.recall(ChatActor.from(identity), id(conversation), id(message));
        return ok(null);
    }

    @DeleteMapping("/{message}")
    public ApiResponse<?> delete(
            CurrentIdentity identity, @PathVariable String conversation, @PathVariable String message) {
        messages.delete(ChatActor.from(identity), id(conversation), id(message));
        return ok(null);
    }

    @GetMapping("/{message}/record")
    public ApiResponse<?> record(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @PathVariable String message,
            @RequestParam(required = false) String asAgent,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return ok(queries.record(ChatActor.from(identity), id(conversation), id(message), asAgent, cursor, limit));
    }

    @PutMapping("/{message}/reaction")
    public ApiResponse<?> reaction(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @PathVariable String message,
            @Valid @RequestBody ReactionRequest request) {
        reactions.set(ChatActor.from(identity), id(conversation), id(message), request.emoji(), request.active());
        return ok(null);
    }
}
