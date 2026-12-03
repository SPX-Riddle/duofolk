package com.duofolk.user.connection;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.account.AccountUrls;
import com.duofolk.user.connection.dto.TicketRequest;
import com.duofolk.user.connection.dto.TicketView;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/ws-tickets")
public class ConnectionTicketController {
    private final ConnectionTicketService tickets;
    private final String publicBaseUrl;
    private final String basePath;

    public ConnectionTicketController(
            ConnectionTicketService tickets,
            @Value("${duofolk.public-base-url}") String publicBaseUrl,
            @Value("${duofolk.base-path}") String basePath) {
        this.tickets = tickets;
        this.publicBaseUrl = publicBaseUrl;
        this.basePath = basePath;
    }

    /** The gateway authenticated this request; its signed identity is the ticket's authorization. */
    @PostMapping
    public ApiResponse<TicketView> issue(@Valid @RequestBody TicketRequest request, CurrentIdentity identity) {
        var issued = tickets.issue(identity, request.channel());
        return ok(new TicketView(
                issued.ticket(),
                issued.expiresAt(),
                socketUrl(publicBaseUrl, basePath, request.channel(), issued.ticket())));
    }

    static String socketUrl(String publicBaseUrl, String basePath, String channel, String ticket) {
        URI base = URI.create(AccountUrls.base(publicBaseUrl, basePath));
        return ("https".equals(base.getScheme()) ? "wss://" : "ws://") + base.getRawAuthority() + base.getRawPath()
                + "/ws/" + channel + "/v1?ticket=" + ticket;
    }
}
