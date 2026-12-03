package com.duofolk.user.account.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/** The friends of up to 100 users, each after its own friend ID ("0" for the first page). */
public record FriendListsRequest(
        @NotNull @Size(min = 1, max = 100) List<@Valid @NotNull User> users) {
    public record User(
            @NotNull @Pattern(regexp = "[0-9]{1,19}") String userId,
            @NotNull @Pattern(regexp = "[0-9]{1,19}") String after) {}
}
