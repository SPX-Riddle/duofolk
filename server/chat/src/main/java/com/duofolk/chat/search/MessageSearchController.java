package com.duofolk.chat.search;

import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/messages")
public class MessageSearchController {
    private final MessageSearch search;

    public MessageSearchController(MessageSearch search) {
        this.search = search;
    }

    @GetMapping("/search")
    public ApiResponse<?> search(
            CurrentIdentity identity,
            @RequestParam String q,
            @RequestParam(required = false) String conversationId,
            @RequestParam(required = false) String asAgent,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return ok(search.search(ChatActor.from(identity), asAgent, q, conversationId, cursor, limit));
    }
}
