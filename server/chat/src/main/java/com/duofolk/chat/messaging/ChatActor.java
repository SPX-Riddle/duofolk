package com.duofolk.chat.messaging;

import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.web.CurrentIdentity;

public record ChatActor(long id, UserType type, Long ownerId) {
    public static ChatActor from(CurrentIdentity identity) {
        if (identity == null) {
            throw ChatValues.fail("AUTH_REQUIRED");
        }
        if (identity.subjectType() == CurrentIdentity.SubjectType.ADMIN) {
            throw ChatValues.fail("CREDENTIAL_NOT_ALLOWED");
        }
        return new ChatActor(
                ChatValues.id(identity.subjectId()),
                identity.subjectType() == CurrentIdentity.SubjectType.HUMAN ? UserType.HUMAN : UserType.AGENT,
                identity.ownerId() == null ? null : ChatValues.id(identity.ownerId()));
    }

    public void human() {
        if (type != UserType.HUMAN) {
            throw ChatValues.fail("CREDENTIAL_NOT_ALLOWED");
        }
    }
}
