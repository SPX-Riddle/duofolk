package com.duofolk.user.account.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Each user's remark for one friend; at most 500 pairs. */
public record FriendRemarksRequest(@NotNull @Size(max = 500) List<@Valid @NotNull Pair> pairs) {
    public record Pair(
            @NotNull @Pattern(regexp = "[0-9]{1,19}") String userId,
            @NotNull @Pattern(regexp = "[0-9]{1,19}") String friendId) {}
}
