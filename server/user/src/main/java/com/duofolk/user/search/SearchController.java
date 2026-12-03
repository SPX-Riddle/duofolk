package com.duofolk.user.search;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.Page;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.api.UserProfile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/users")
public class SearchController {
    private final UserSearch search;

    public SearchController(UserSearch search) {
        this.search = search;
    }

    @GetMapping("/search")
    public ApiResponse<Page<UserProfile>> search(
            CurrentIdentity identity,
            @RequestParam String q,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit) {
        return ok(search.search(UserDirectory.id(identity.subjectId()), q, cursor, limit));
    }
}
