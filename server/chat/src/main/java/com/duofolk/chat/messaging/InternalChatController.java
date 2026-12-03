package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.dto.WarningRequest;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.IdentityHeaders;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.common.web.ApiResponses.ok;

/** Calls from the admin service only. */
@RestController
@RequestMapping("/internal/v1/chat")
public class InternalChatController {
    private static final String ADMIN = "admin";

    private final ChatAdministration admin;

    public InternalChatController(ChatAdministration admin) {
        this.admin = admin;
    }

    @PostMapping("/warnings")
    public ApiResponse<?> warning(@Valid @RequestBody WarningRequest request, HttpServletRequest http) {
        administrator(http);
        return ok(admin.warn(request));
    }

    @GetMapping("/warnings/{operation}")
    public ApiResponse<?> warningStatus(@PathVariable String operation, HttpServletRequest http) {
        administrator(http);
        return ok(admin.status(operation));
    }

    @GetMapping("/agents/{agent}")
    public ApiResponse<?> agent(@PathVariable String agent, HttpServletRequest http) {
        administrator(http);
        return ok(admin.agent(id(agent)));
    }

    private static void administrator(HttpServletRequest request) {
        if (!ADMIN.equals(request.getHeader(IdentityHeaders.INTERNAL_CALLER))) {
            throw fail("FORBIDDEN");
        }
    }
}
