package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.account.UserDirectory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/me")
public class MeController {
    private final UserDirectory users;

    public MeController(UserDirectory users) {
        this.users = users;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> me(CurrentIdentity identity) {
        if (identity.subjectType() == CurrentIdentity.SubjectType.ADMIN) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Administrator credential is not accepted");
        }
        return ok(users.self(Long.parseLong(identity.subjectId())));
    }
}
