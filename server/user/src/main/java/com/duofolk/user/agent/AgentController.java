package com.duofolk.user.agent;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.common.web.PublicEndpoint;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.agent.dto.AgentOperationView;
import com.duofolk.user.agent.dto.AgentView;
import com.duofolk.user.agent.dto.OnboardRequest;
import com.duofolk.user.agent.dto.OnboardingCodeView;
import com.duofolk.user.agent.dto.OnboardingResult;
import com.duofolk.user.auth.AuthRateLimits;
import com.duofolk.user.auth.RequestMetadata;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/agents")
public class AgentController {
    private final AgentService agents;
    private final AuthRateLimits rates;
    private final RequestMetadata metadata;

    public AgentController(AgentService agents, AuthRateLimits rates, RequestMetadata metadata) {
        this.agents = agents;
        this.rates = rates;
        this.metadata = metadata;
    }

    @PostMapping("/onboarding-codes")
    public ApiResponse<OnboardingCodeView> issueCode(CurrentIdentity identity) {
        return ok(agents.issueCode(UserDirectory.human(identity)));
    }

    @PublicEndpoint
    @PostMapping("/onboard")
    public ApiResponse<OnboardingResult> onboard(@Valid @RequestBody OnboardRequest request, HttpServletRequest http) {
        rates.check("onboard-ip", metadata.clientIp(http), 60);
        return ok(agents.onboard(request));
    }

    @GetMapping("/onboarding-operations/{operationId}")
    public ApiResponse<AgentOperationView> operation(CurrentIdentity identity, @PathVariable String operationId) {
        return ok(agents.operation(UserDirectory.human(identity), operationId));
    }

    @GetMapping
    public ApiResponse<List<AgentView>> list(CurrentIdentity identity) {
        return ok(agents.list(UserDirectory.human(identity)));
    }
}
