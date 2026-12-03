package com.duofolk.user.agent;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.Product;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.AccountUrls;
import com.duofolk.user.agent.dto.AgentOperationView;
import com.duofolk.user.agent.dto.AgentView;
import com.duofolk.user.agent.dto.OnboardRequest;
import com.duofolk.user.agent.dto.OnboardingCodeView;
import com.duofolk.user.agent.dto.OnboardingResult;
import com.duofolk.user.agent.entity.AgentViewRow;
import com.duofolk.user.agent.mapper.AgentMapper;
import com.duofolk.user.agent.mapper.OnboardingCodeMapper;
import com.duofolk.user.agent.model.OnboardingState;
import com.duofolk.user.auth.RandomCredentials;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class AgentService {
    private final AgentMapper agents;
    private final OnboardingCodeMapper onboarding;
    private final AgentTransactions transactions;
    private final String publicBaseUrl;

    public AgentService(
            AgentMapper agents,
            OnboardingCodeMapper onboarding,
            AgentTransactions transactions,
            @Value("${duofolk.public-base-url}") String publicBaseUrl) {
        this(agents, onboarding, transactions, publicBaseUrl, "", 3);
    }

    @Autowired
    public AgentService(
            AgentMapper agents,
            OnboardingCodeMapper onboarding,
            AgentTransactions transactions,
            @Value("${duofolk.public-base-url}") String publicBaseUrl,
            @Value("${duofolk.base-path}") String basePath,
            @Value("${duofolk.default-agent-limit}") int defaultAgentLimit) {
        if (defaultAgentLimit < -1 || defaultAgentLimit > 100000) {
            throw new IllegalArgumentException("DEFAULT_AGENT_LIMIT must be -1 or 0..100000");
        }
        this.agents = agents;
        this.onboarding = onboarding;
        this.transactions = transactions;
        this.publicBaseUrl = AccountUrls.base(publicBaseUrl, basePath);
    }

    public OnboardingCodeView issueCode(long ownerId) {
        String raw = RandomCredentials.create(Product.CONNECTOR_TOKEN_PREFIX);
        String operationId = UUID.randomUUID().toString();
        Instant expires = Instant.now().plusSeconds(600);
        transactions.issueCode(ownerId, operationId, RandomCredentials.digest(raw), expires);
        return new OnboardingCodeView(
                raw,
                operationId,
                expires,
                "Connect yourself: follow " + publicBaseUrl + "/connect.md using onboarding code " + raw
                        + " (valid for 10 minutes).");
    }

    public OnboardingCodeView reconnect(long ownerId, long agentId) {
        String raw = RandomCredentials.create(Product.CONNECTOR_TOKEN_PREFIX);
        String operation = UUID.randomUUID().toString();
        Instant expires = Instant.now().plusSeconds(600);
        transactions.reconnect(ownerId, agentId, operation, RandomCredentials.digest(raw), expires);
        return new OnboardingCodeView(
                raw,
                operation,
                expires,
                "Reconnect yourself: follow " + publicBaseUrl + "/connect.md using onboarding code " + raw
                        + " (valid for 10 minutes).");
    }

    public OnboardingResult onboard(OnboardRequest request) {
        validate(request);
        String digest = RandomCredentials.digest(request.code());
        // The owner is read before the transaction so its first statement is the owner lock.
        Long owner = onboarding.selectOwnerIdByDigest(digest);
        if (owner == null) {
            throw failure(ProtocolError.INVITE_CODE_INVALID, "Invalid onboarding code");
        }
        // A short-code collision rolls back the complete attempt, including its outbox.
        for (int attempt = 0; attempt < 8; attempt++) {
            try {
                return transactions.redeem(request, digest, owner);
            } catch (DuplicateKeyException collision) {
                if (attempt == 7) {
                    throw new ApiException(ErrorCode.UNAVAILABLE, "Please retry onboarding");
                }
            }
        }
        throw new IllegalStateException("Unreachable");
    }

    public AgentOperationView operation(long ownerId, String operationId) {
        var code = onboarding.findByOwnerAndOperation(ownerId, operationId);
        if (code == null) {
            throw failure(ProtocolError.NOT_FOUND, "Onboarding operation not found");
        }
        OnboardingState state = code.isRevoked()
                ? OnboardingState.REVOKED
                : code.getUsedAt() != null
                        ? OnboardingState.COMPLETED
                        : code.getExpiresAt().isAfter(Instant.now())
                                ? OnboardingState.PENDING
                                : OnboardingState.EXPIRED;
        return new AgentOperationView(
                code.getOperationId(),
                state.value(),
                state == OnboardingState.COMPLETED && code.getAgentId() != null
                        ? Long.toString(code.getAgentId())
                        : null);
    }

    public List<AgentView> list(long ownerId) {
        return agents.viewsByOwner(ownerId).stream().map(AgentService::view).toList();
    }

    private static AgentView view(AgentViewRow row) {
        return new AgentView(
                Long.toString(row.getId()),
                row.getNickname(),
                row.getRuntimeKind(),
                row.getStatus().value(),
                row.isCredentialValid(),
                row.getCleanupStatus().value());
    }

    static void validate(OnboardRequest request) {
        OnboardingRules.validate(request);
    }

    static String defaultName(String owner, String runtime) {
        return OnboardingRules.defaultName(owner, runtime, "en");
    }

    static String defaultName(String owner, String runtime, String language) {
        return OnboardingRules.defaultName(owner, runtime, language);
    }

    private static ApiException failure(ProtocolError code, String message) {
        return new ApiException(ErrorCode.fromCode(code.code), message);
    }
}
