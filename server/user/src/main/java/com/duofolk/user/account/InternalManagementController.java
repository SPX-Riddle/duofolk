package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.user.account.dto.ManagementCommand;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/internal/v1/management")
public class InternalManagementController {
    private final ManagementQueries queries;
    private final ManagementWrites writes;

    public InternalManagementController(ManagementQueries queries, ManagementWrites writes) {
        this.queries = queries;
        this.writes = writes;
    }

    @GetMapping("/users")
    public ApiResponse<?> users(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit,
            HttpServletRequest http) {
        admin(http);
        return ok(queries.users(q, type, status, cursor, limit));
    }

    @GetMapping("/users/{id}")
    public ApiResponse<?> user(
            @PathVariable String id, @RequestParam(defaultValue = "0") long agentsAfter, HttpServletRequest http) {
        admin(http);
        if (agentsAfter < 0) {
            throw new IllegalArgumentException();
        }
        return ok(queries.detail(UserDirectory.id(id), agentsAfter));
    }

    @PostMapping("/operations")
    public ApiResponse<?> execute(@Valid @RequestBody ManagementCommand body, HttpServletRequest http) {
        admin(http);
        return ok(writes.execute(body));
    }

    @GetMapping("/operations/{id}")
    public ApiResponse<?> receipt(@PathVariable String id, @RequestParam String action, HttpServletRequest http) {
        admin(http);
        return ok(writes.receipt(id, action));
    }

    @GetMapping("/invites")
    public ApiResponse<?> invites(
            @RequestParam(required = false) String batchId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit,
            HttpServletRequest http) {
        admin(http);
        return ok(writes.list(batchId, status, cursor, limit));
    }

    private static void admin(HttpServletRequest request) {
        if (!"admin".equals(request.getHeader("X-Internal-Caller"))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Administrator service required");
        }
    }
}
