package com.duofolk.chat.connection;

import com.duofolk.chat.connection.dto.PresenceQueryRequest;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/presence")
public class PresenceController {
    private final PresenceService presence;

    public PresenceController(PresenceService presence) {
        this.presence = presence;
    }

    @PostMapping("/query")
    public ApiResponse<?> query(CurrentIdentity identity, @Valid @RequestBody PresenceQueryRequest request) {
        return ok(presence.query(ChatActor.from(identity), request.userIds()));
    }
}
