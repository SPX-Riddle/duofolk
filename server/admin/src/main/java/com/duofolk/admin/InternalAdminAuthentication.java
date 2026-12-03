package com.duofolk.admin;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/internal/v1/auth")
public class InternalAdminAuthentication {
    private final AdminSessions sessions;

    public InternalAdminAuthentication(AdminSessions sessions) {
        this.sessions = sessions;
    }

    @PostMapping("/authenticate")
    public ApiResponse<AuthenticatedSubject> authenticate(
            @Valid @RequestBody AuthenticationRequest body, HttpServletRequest request) {
        if (!"gateway".equals(request.getHeader("X-Internal-Caller"))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Gateway caller required");
        }
        if (!"adminSession".equals(body.kind())) {
            throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Administrator credential required");
        }
        var session = sessions.require(body.credential());
        return ok(new AuthenticatedSubject(
                session.owner(),
                "admin",
                null,
                session.digest(),
                Long.parseLong(session.guard().split(":", 3)[1])));
    }
}
