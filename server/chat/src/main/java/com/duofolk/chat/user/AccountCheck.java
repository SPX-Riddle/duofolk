package com.duofolk.chat.user;

import java.util.List;
import java.util.Map;

/** Rejects a connection whose session, credential or account is no longer valid. */
@FunctionalInterface
public interface AccountCheck {
    void check(TicketAuthorization auth);

    /**
     * Checks an Agent connection like {@link #check} and tells whether {@code connection} is still registered
     * for the Agent; a connection that replaced it removes the registration.
     */
    default boolean current(TicketAuthorization auth, String connection) {
        check(auth);
        return true;
    }

    /**
     * Checks like {@link #check} and returns the values of other fields of the account record, read together with
     * the check; a field without a value is absent. A check without the record has no such fields to read.
     */
    default Map<String, String> checkReading(TicketAuthorization auth, List<String> fields) {
        check(auth);
        return Map.of();
    }
}
