package com.duofolk.admin;

import com.duofolk.admin.dto.AdminCreateRequest;
import com.duofolk.admin.dto.AdminCreatedView;
import com.duofolk.admin.dto.AdminUpdateRequest;
import com.duofolk.admin.dto.AdminView;
import com.duofolk.admin.dto.LoginRequest;
import com.duofolk.admin.dto.PasswordChangeRequest;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.InternalSignature;
import com.duofolk.common.core.config.DeploymentProperties;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.common.web.IdentityInterceptor;
import com.duofolk.common.web.PublicEndpoint;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/admin/v1")
public class AdminController {
    private final AdminAccounts accounts;
    private final AdminSessions sessions;
    private final AdminLoginLimits limits;
    private final DeploymentProperties deployment;
    private final String cookiePath;
    private final boolean secure;

    public AdminController(
            AdminAccounts accounts,
            AdminSessions sessions,
            AdminLoginLimits limits,
            DeploymentProperties deployment,
            @Value("${duofolk.public-base-url}") String publicUrl) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.limits = limits;
        this.deployment = deployment;
        String base = deployment.basePath();
        cookiePath = (base == null || base.isBlank() || "/".equals(base) ? "" : base) + "/api/admin/";
        secure = "https".equalsIgnoreCase(URI.create(publicUrl).getScheme());
    }

    @PublicEndpoint
    @PostMapping("/auth/login")
    public ResponseEntity<ApiResponse<Map<String, AdminView>>> login(
            @Valid @RequestBody LoginRequest body, HttpServletRequest request) {
        String username = Objects.toString(body.username(), "");
        limits.check(username, clientIp(request));
        AdminSessions.Issued issued;
        try {
            issued = accounts.login(username, body.password());
        } catch (ApiException failure) {
            if (failure.error().code() == ProtocolError.ADMIN_LOGIN_FAILED.code) {
                limits.failed(username);
            }
            throw failure;
        }
        limits.succeeded(username);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie(issued.credential(), sessions.lifetime()))
                .body(ok(Map.of("admin", issued.session().view())));
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<ApiResponse<Void>> logout(HttpServletRequest request) {
        String actor = actor(request);
        sessions.logout(actor);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO))
                .body(ok(null));
    }

    @GetMapping("/me")
    public ApiResponse<AdminView> me(HttpServletRequest request) {
        return ok(sessions.requireDigest(actor(request)).view());
    }

    @PutMapping("/me/password")
    public ApiResponse<Void> password(@Valid @RequestBody PasswordChangeRequest body, HttpServletRequest request) {
        accounts.changePassword(actor(request), body.oldPassword(), body.newPassword());
        return ok(null);
    }

    @GetMapping("/admins")
    public ApiResponse<List<AdminView>> list(
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "20") int limit,
            HttpServletRequest request) {
        return ok(accounts.list(actor(request), after, limit));
    }

    @PostMapping("/admins")
    public ApiResponse<AdminCreatedView> create(
            @Valid @RequestBody AdminCreateRequest body, HttpServletRequest request) {
        return ok(accounts.create(actor(request), body.username(), body.role()));
    }

    @PatchMapping("/admins/{id}")
    public ApiResponse<Void> update(
            @PathVariable long id, @Valid @RequestBody AdminUpdateRequest body, HttpServletRequest request) {
        accounts.update(actor(request), id, body.role(), body.status());
        return ok(null);
    }

    @PutMapping("/admins/{id}/password")
    public ApiResponse<Void> setPassword(
            @PathVariable long id, @Valid @RequestBody PasswordChangeRequest body, HttpServletRequest request) {
        accounts.setPassword(actor(request), id, body.newPassword());
        return ok(null);
    }

    @PostMapping("/admins/{id}/reset-password")
    public ApiResponse<Map<String, String>> reset(@PathVariable long id, HttpServletRequest request) {
        return ok(Map.of("initialPassword", accounts.resetPassword(actor(request), id)));
    }

    static String actor(HttpServletRequest request) {
        var identity = (CurrentIdentity) request.getAttribute(IdentityInterceptor.ATTRIBUTE);
        if (identity == null
                || identity.subjectType() != CurrentIdentity.SubjectType.ADMIN
                || identity.credentialKind() != CurrentIdentity.CredentialKind.ADMIN_SESSION) {
            throw new ApiException(ErrorCode.AUTH_REQUIRED, "Administrator session required");
        }
        return identity.credentialId();
    }

    private String clientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Internal-Client-IP");
        try {
            long expires = Long.parseLong(request.getHeader("X-Internal-Client-Expires"));
            if (ip != null
                    && InternalSignature.verify(
                            "gateway-client:" + ip,
                            expires,
                            request.getHeader("X-Internal-Client-Signature"),
                            deployment.internalSecret(),
                            deployment.internalSecretPrevious(),
                            Clock.systemUTC())) {
                return ip;
            }
        } catch (IllegalArgumentException invalid) {
            /* Direct calls use the network peer. */
        }
        return Objects.toString(request.getRemoteAddr(), "unknown");
    }

    private String cookie(String value, Duration age) {
        return ResponseCookie.from("asid", value)
                .path(cookiePath)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .maxAge(age)
                .build()
                .toString();
    }
}
