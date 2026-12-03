package com.duofolk.chat.delivery;

import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/agent-runtimes")
public class AgentRuntimeController {
    private final AgentRuntimes runtimes;

    public AgentRuntimeController(AgentRuntimes runtimes) {
        this.runtimes = runtimes;
    }

    @GetMapping
    public ApiResponse<?> query(CurrentIdentity identity, @RequestParam List<String> agentIds) {
        return ok(runtimes.query(ChatActor.from(identity), agentIds));
    }
}
