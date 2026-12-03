package com.duofolk.chat.delivery;

import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static com.duofolk.chat.messaging.ChatValues.id;

/** The users a turn prompt names: the Agent, its owner, the senders, the group's other Agents and a requester. */
final class PromptProfiles {
    private PromptProfiles() {}

    static Set<Long> ids(ConversationTurns.Snapshot snapshot, JsonMapper json) {
        var ids = new LinkedHashSet<Long>();
        ids.add(snapshot.turn().getAgentId());
        ids.add(snapshot.turn().getOwnerId());
        if (snapshot.message().getSenderId() != null) {
            ids.add(snapshot.message().getSenderId());
        }
        for (var row : snapshot.history()) {
            if (row.getSenderId() != null) {
                ids.add(row.getSenderId());
            }
        }
        ids.addAll(snapshot.groupAgents());
        var params = json.readTree(snapshot.message().getContent()).path("params");
        for (String field : List.of("fromId", "fromUserId", "requesterId")) {
            if (params.path(field).isString()) {
                ids.add(id(params.path(field).asText()));
            }
        }
        return ids;
    }
}
