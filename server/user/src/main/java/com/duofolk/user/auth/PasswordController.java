package com.duofolk.user.auth;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.common.web.PublicEndpoint;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.auth.dto.PasswordChangeRequest;
import com.duofolk.user.auth.dto.PasswordResetRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1")
public class PasswordController {
    private final PasswordService passwords;
    private final RequestMetadata metadata;

    public PasswordController(PasswordService passwords, RequestMetadata metadata) {
        this.passwords = passwords;
        this.metadata = metadata;
    }

    @PublicEndpoint
    @PostMapping("/auth/password-reset")
    public ApiResponse<Void> reset(@Valid @RequestBody PasswordResetRequest request, HttpServletRequest http) {
        passwords.reset(
                request.email(),
                request.code(),
                request.newPassword(),
                metadata.clientIp(http),
                request.captchaToken());
        return ok(null);
    }

    @PostMapping("/me/password")
    public ApiResponse<Void> change(
            CurrentIdentity identity, @Valid @RequestBody PasswordChangeRequest request, HttpServletRequest http) {
        passwords.change(
                UserDirectory.human(identity),
                AuthController.sessionId(http),
                request.oldPassword(),
                request.newPassword());
        return ok(null);
    }
}
