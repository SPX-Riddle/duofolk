package com.duofolk.admin;

import com.duofolk.admin.dto.AgentLimitRequest;
import com.duofolk.admin.dto.BanRequest;
import com.duofolk.admin.dto.InviteBatchRequest;
import com.duofolk.admin.dto.OperationRequest;
import com.duofolk.admin.dto.VoidInvitesRequest;
import com.duofolk.admin.dto.WarningRequest;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.JacksonDefaults;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.duofolk.admin.AdminController.actor;
import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/admin/v1")
public class ManagementController {
    private final AdminAccounts accounts;
    private final ManagementBackend backend;
    private final ManagementOperations operations;

    public ManagementController(AdminAccounts accounts, ManagementBackend backend, ManagementOperations operations) {
        this.accounts = accounts;
        this.backend = backend;
        this.operations = operations;
    }

    @GetMapping("/users")
    public ApiResponse<?> users(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit,
            HttpServletRequest http) {
        accounts.authorize(actor(http), false, false);
        return ok(backend.users(query("q", q, "type", type, "status", status, "cursor", cursor, "limit", limit)));
    }

    @GetMapping("/users/{id}")
    public ApiResponse<?> user(
            @PathVariable String id, @RequestParam(defaultValue = "0") long agentsAfter, HttpServletRequest http) {
        accounts.authorize(actor(http), false, false);
        if (agentsAfter < 0) {
            throw AdminErrors.invalid("Invalid Agent page");
        }
        return ok(backend.user(id(id), agentsAfter));
    }

    @PostMapping("/users/{id}/ban")
    public ApiResponse<?> ban(@PathVariable String id, @Valid @RequestBody BanRequest body, HttpServletRequest http) {
        id = id(id);
        text(body.reason(), 1, 500);
        return ok(operations.execute(
                actor(http), body.operationId(), "ban", id, Map.of("userId", id, "reason", body.reason())));
    }

    @PostMapping("/users/{id}/unban")
    public ApiResponse<?> unban(
            @PathVariable String id, @Valid @RequestBody OperationRequest body, HttpServletRequest http) {
        id = id(id);
        return ok(operations.execute(actor(http), body.operationId(), "unban", id, Map.of("userId", id)));
    }

    @PutMapping("/users/{id}/agent-limit")
    public ApiResponse<?> limit(@PathVariable String id, @Valid @RequestBody JsonNode value, HttpServletRequest http) {
        if (!value.has("limit")) {
            throw AdminErrors.invalid("limit is required; use null to restore the default");
        }
        var body = JacksonDefaults.mapper().treeToValue(value, AgentLimitRequest.class);
        id = id(id);
        if (body.limit() != null && (body.limit() < -1 || body.limit() > 100000)) {
            throw AdminErrors.invalid("Invalid Agent limit");
        }
        var request = new LinkedHashMap<String, Object>();
        request.put("userId", id);
        request.put("limit", body.limit());
        return ok(operations.execute(actor(http), body.operationId(), "agentLimit", id, request));
    }

    @PostMapping("/users/{id}/warnings")
    public ApiResponse<?> warning(
            @PathVariable String id, @Valid @RequestBody WarningRequest body, HttpServletRequest http) {
        id = id(id);
        ManagementOperations.validateOperation(body.warningId());
        text(body.text(), 1, 1000);
        return ok(operations.execute(
                actor(http),
                warningOperation(id, body.warningId()),
                "warning",
                id,
                Map.of("userId", id, "text", body.text())));
    }

    @GetMapping("/users/{id}/warnings/{warningId}")
    public ApiResponse<?> warningStatus(
            @PathVariable String id, @PathVariable String warningId, HttpServletRequest http) {
        ManagementOperations.validateOperation(warningId);
        return ok(operations.status(actor(http), warningOperation(id(id), warningId)));
    }

    @GetMapping("/operations/{operation}")
    public ApiResponse<?> operation(@PathVariable String operation, HttpServletRequest http) {
        return ok(operations.status(actor(http), operation));
    }

    @PostMapping("/invite-codes")
    public ApiResponse<?> generate(@Valid @RequestBody InviteBatchRequest body, HttpServletRequest http) {
        text(body.note(), 0, 200);
        return ok(operations.execute(
                actor(http),
                body.operationId(),
                "inviteCreate",
                null,
                Map.of("count", body.count(), "note", body.note())));
    }

    @GetMapping("/invite-codes")
    public ApiResponse<?> invites(
            @RequestParam(required = false) String batchId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit,
            HttpServletRequest http) {
        accounts.authorize(actor(http), false, false);
        return ok(backend.invites(query("batchId", batchId, "status", status, "cursor", cursor, "limit", limit)));
    }

    @PostMapping("/invite-codes/void")
    public ApiResponse<?> revoke(@Valid @RequestBody VoidInvitesRequest body, HttpServletRequest http) {
        var request = new LinkedHashMap<String, Object>();
        if (body.batchId() != null) {
            request.put("batchId", body.batchId());
        } else {
            request.put("codes", body.codes());
        }
        return ok(operations.execute(actor(http), body.operationId(), "inviteVoid", null, request));
    }

    private static String id(String value) {
        try {
            if (value == null || !value.matches("[0-9]+") || Long.parseLong(value) < 1) {
                throw new IllegalArgumentException();
            }
            return Long.toString(Long.parseLong(value));
        } catch (IllegalArgumentException invalid) {
            throw AdminErrors.invalid("Invalid user ID");
        }
    }

    private static void text(String value, int minimum, int maximum) {
        if (value == null
                || value.strip().codePointCount(0, value.strip().length()) < minimum
                || value.codePointCount(0, value.length()) > maximum) {
            throw AdminErrors.invalid("Invalid text length");
        }
    }

    private static String warningOperation(String id, String warning) {
        return AdminSessions.digest("warning:" + id + ":" + warning);
    }

    private static Map<String, Object> query(Object... parameters) {
        var query = new LinkedHashMap<String, Object>();
        for (int i = 0; i < parameters.length; i += 2) {
            if (parameters[i + 1] != null) {
                query.put(parameters[i].toString(), parameters[i + 1]);
            }
        }
        return query;
    }
}
