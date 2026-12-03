package com.duofolk.user.events;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.user.agent.mapper.AgentOperationMapper;
import com.duofolk.user.events.dto.EventReceiptRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

/**
 * Chat's report that a deactivated Agent's cleanup finished; ordinary events are delivered without receipts. One read
 * names the event, one conditional update completes the operation and the Agent's cleanup, so no transaction is
 * needed and a repeated receipt changes nothing more.
 */
@RestController
@RequestMapping("/internal/v1/user-events")
public class AccountEventReceipts {
    private final AgentOperationMapper operations;

    public AccountEventReceipts(AgentOperationMapper operations) {
        this.operations = operations;
    }

    @PostMapping("/receipts")
    public ApiResponse<Void> receipt(@Valid @RequestBody EventReceiptRequest request, HttpServletRequest http) {
        if (!"chat".equals(http.getHeader("X-Internal-Caller"))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Receipt caller is not the destination");
        }
        var event = operations.findReceiptEvent(request.taskId(), request.eventId(), request.recoveryGeneration());
        if (event == null) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Unknown event receipt");
        }
        // Only an Agent's deactivation has a receipt: chat reports that the Agent's cleanup finished.
        if (!event.isDeactivation()) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "The event has no cleanup to report");
        }
        if (event.getOperationId() != null) {
            operations.completeCleanup(event.getOperationId(), event.getAggregateId(), event.getAggregateVersion());
        }
        return ok(null);
    }
}
