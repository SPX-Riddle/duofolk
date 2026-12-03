package com.duofolk.user.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/** At most 500 friendship questions, answered in request order. */
public record FriendCheckRequest(@NotNull @Size(max = 500) List<@Valid @NotNull Pair> pairs) {
    public record Pair(
            @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String userId,
            @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String friendId) {}
}
