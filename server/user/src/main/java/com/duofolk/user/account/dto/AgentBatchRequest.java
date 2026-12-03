package com.duofolk.user.account.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** At most 500 Agent IDs; the answer omits the IDs that are not Agents. */
public record AgentBatchRequest(@NotNull @Size(max = 500) List<String> ids) {}
