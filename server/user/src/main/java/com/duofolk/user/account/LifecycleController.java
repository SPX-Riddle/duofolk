package com.duofolk.user.account;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.account.dto.DeactivateRequest;
import com.duofolk.user.account.dto.LifecycleOperationView;
import com.duofolk.user.account.dto.LifecycleRequest;
import com.duofolk.user.agent.AgentService;
import com.duofolk.user.agent.dto.OnboardingCodeView;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1")
public class LifecycleController {
    private final AccountLifecycle lifecycle;
    private final AgentService agents;

    public LifecycleController(AccountLifecycle lifecycle, AgentService agents) {
        this.lifecycle = lifecycle;
        this.agents = agents;
    }

    @DeleteMapping("/agents/{agentId}")
    public ApiResponse<LifecycleOperationView> deactivate(
            CurrentIdentity identity, @PathVariable String agentId, @Valid @RequestBody LifecycleRequest request) {
        return ok(lifecycle.deactivateAgent(
                UserDirectory.id(agentId),
                UserDirectory.human(identity),
                request.operationId(),
                request.requestCreatedAt()));
    }

    @PostMapping("/agents/self/uninstall")
    public ApiResponse<LifecycleOperationView> uninstall(
            CurrentIdentity identity, @Valid @RequestBody LifecycleRequest request) {
        if (identity.subjectType() != CurrentIdentity.SubjectType.AGENT) {
            throw AccountAccess.fail(ProtocolError.CREDENTIAL_NOT_ALLOWED, "Agent credential required");
        }
        return ok(lifecycle.deactivateAgent(
                UserDirectory.id(identity.subjectId()), null, request.operationId(), request.requestCreatedAt()));
    }

    @GetMapping("/agents/{agentId}/operations/{operationId}")
    public ApiResponse<LifecycleOperationView> operation(
            CurrentIdentity identity, @PathVariable String agentId, @PathVariable String operationId) {
        return ok(lifecycle.query(UserDirectory.human(identity), UserDirectory.id(agentId), operationId));
    }

    @PostMapping("/agents/{agentId}/reconnect")
    public ApiResponse<OnboardingCodeView> reconnect(CurrentIdentity identity, @PathVariable String agentId) {
        return ok(agents.reconnect(UserDirectory.human(identity), UserDirectory.id(agentId)));
    }

    @DeleteMapping("/me")
    public ApiResponse<Void> human(CurrentIdentity identity, @Valid @RequestBody DeactivateRequest request) {
        lifecycle.deactivateHuman(UserDirectory.human(identity), request.password());
        return ok(null);
    }
}
