package com.duofolk.user.auth;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.PublicEndpoint;
import com.duofolk.user.auth.dto.ChallengeRequest;
import com.duofolk.user.auth.dto.ChallengeView;
import com.duofolk.user.auth.dto.EmailCodeRequest;
import com.duofolk.user.auth.dto.LoginRequest;
import com.duofolk.user.auth.dto.LoginView;
import com.duofolk.user.auth.dto.RegisterRequest;
import com.duofolk.user.auth.dto.UserView;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Duration;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private static final Logger LOG = LoggerFactory.getLogger(AuthController.class);
    private final AuthService auth;
    private final AuthenticationEntryPoints entryPoints;
    private final RequestMetadata metadata;
    private final String cookiePath;
    private final boolean secureCookie;
    private final Duration sessionAge;

    public AuthController(
            AuthService auth,
            AuthenticationEntryPoints entryPoints,
            RequestMetadata metadata,
            @Value("${duofolk.base-path}") String basePath,
            @Value("${duofolk.public-base-url}") String publicBaseUrl,
            @Value("${duofolk.auth.session-days}") int sessionDays) {
        this.sessionAge = Duration.ofDays(sessionDays);
        this.auth = auth;
        this.entryPoints = entryPoints;
        this.metadata = metadata;
        this.cookiePath = normalizeCookiePath(basePath);
        this.secureCookie = "https".equalsIgnoreCase(URI.create(publicBaseUrl).getScheme());
    }

    @PublicEndpoint
    @PostMapping("/challenges")
    public ApiResponse<ChallengeView> challenge(@Valid @RequestBody ChallengeRequest request, HttpServletRequest http) {
        return ok(entryPoints.challenge(request.action(), metadata.clientIp(http)));
    }

    @PublicEndpoint
    @PostMapping("/email-codes")
    public ApiResponse<Void> issueEmailCode(@Valid @RequestBody EmailCodeRequest request, HttpServletRequest http) {
        entryPoints.sendCode(
                request.email(),
                request.purpose(),
                AuthenticationEntryPoints.language(http.getHeader("Accept-Language")),
                metadata.clientIp(http),
                request.captchaToken(),
                request.inviteCode());
        return ok(null);
    }

    @PublicEndpoint
    @PostMapping("/register")
    public ResponseEntity<ApiResponse<LoginView>> register(
            @Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        var result = entryPoints.register(
                request.email(),
                request.code(),
                request.password(),
                request.nickname(),
                AuthenticationEntryPoints.language(http.getHeader("Accept-Language")),
                metadata.clientIp(http),
                request.inviteCode());
        return registered(result);
    }

    ResponseEntity<ApiResponse<LoginView>> registered(AuthService.RegistrationResult result) {
        return withSession(result.session(), ok(new LoginView(UserView.from(result.account()))), HttpStatus.OK);
    }

    @PublicEndpoint
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<LoginView>> login(
            @Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        AuthService.LoginResult result =
                entryPoints.login(request.email(), request.password(), metadata.clientIp(http), request.captchaToken());
        return withSession(result.session(), ok(new LoginView(UserView.from(result.account()))), HttpStatus.OK);
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(HttpServletRequest request) {
        auth.logout(sessionId(request));
        ResponseCookie expired = ResponseCookie.from("sid", "")
                .httpOnly(true)
                .secure(secureCookie)
                .sameSite("Lax")
                .path(cookiePath)
                .maxAge(Duration.ZERO)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, expired.toString())
                .body(ok(null));
    }

    private <T> ResponseEntity<ApiResponse<T>> withSession(
            SessionRecord session, ApiResponse<T> body, HttpStatus status) {
        ResponseCookie cookie = ResponseCookie.from("sid", session.sessionId())
                .httpOnly(true)
                .secure(secureCookie)
                .sameSite("Lax")
                .path(cookiePath)
                .maxAge(sessionAge)
                .build();
        return ResponseEntity.status(status)
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(body);
    }

    public static String sessionId(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return null;
        }
        for (Cookie cookie : request.getCookies()) {
            if ("sid".equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private static String normalizeCookiePath(String basePath) {
        if (basePath == null || basePath.isBlank() || "/".equals(basePath.trim())) {
            return "/";
        }
        String path = basePath.trim();
        return path.startsWith("/") ? path.replaceAll("/+$", "") : "/" + path.replaceAll("/+$", "");
    }
}
