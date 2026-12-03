package com.duofolk.user.account;

import com.duofolk.common.web.PublicEndpoint;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/** Public avatar files; a key never changes content, so responses are cached for a year. */
@RestController
@RequestMapping("/files/avatars")
public class AvatarFileController {
    private static final Duration CACHE = Duration.ofDays(365);

    private final AvatarService avatars;

    public AvatarFileController(AvatarService avatars) {
        this.avatars = avatars;
    }

    @PublicEndpoint
    @GetMapping("/{key}")
    public ResponseEntity<byte[]> read(@PathVariable String key) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(AvatarService.contentType(key)))
                .cacheControl(CacheControl.maxAge(CACHE).cachePublic().immutable())
                .body(avatars.read(key));
    }
}
