package com.duofolk.user.auth;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.user.api.AuthenticatedSubject;
import com.duofolk.user.api.AuthenticationRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/internal/v1/auth")
public class InternalAuthenticationController {
    private final CredentialAuthentication authentication;

    public InternalAuthenticationController(CredentialAuthentication authentication) {
        this.authentication = authentication;
    }

    @PostMapping("/authenticate")
    public ApiResponse<AuthenticatedSubject> authenticate(@Valid @RequestBody AuthenticationRequest request) {
        return ok(authentication.authenticate(request));
    }
}
