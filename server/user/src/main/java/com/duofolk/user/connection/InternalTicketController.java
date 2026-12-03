package com.duofolk.user.connection;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.user.api.TicketAuthorization;
import com.duofolk.user.connection.dto.TicketConsumeRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/internal/v1/ws-tickets")
public class InternalTicketController {
    private final ConnectionTicketService tickets;
    private final TicketAuthority authority;

    public InternalTicketController(ConnectionTicketService tickets, TicketAuthority authority) {
        this.tickets = tickets;
        this.authority = authority;
    }

    @PostMapping("/recheck")
    public ApiResponse<TicketAuthorization> recheck(@Valid @RequestBody TicketAuthorization authorization) {
        authority.recheck(authorization);
        return ok(authorization);
    }

    @PostMapping("/consume")
    public ApiResponse<TicketAuthorization> consume(@Valid @RequestBody TicketConsumeRequest request) {
        return ok(tickets.consume(request.ticket(), request.channel(), Instant.now()));
    }

    @PostMapping("/activity")
    public ApiResponse<TicketAuthorization> activity(@Valid @RequestBody TicketAuthorization authorization) {
        authority.activity(authorization);
        return ok(authorization);
    }
}
