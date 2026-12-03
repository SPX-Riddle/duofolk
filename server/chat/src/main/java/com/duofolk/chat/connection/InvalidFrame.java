package com.duofolk.chat.connection;

import com.duofolk.common.core.ApiException;

import java.util.function.Supplier;

/**
 * A frame whose data could not be read: the client broke the protocol, so the connection closes with 4000. Only the
 * reading of a frame throws it; any other unexpected failure is the server's and keeps the connection.
 */
public final class InvalidFrame extends RuntimeException {
    public InvalidFrame(Throwable cause) {
        super("The frame data cannot be read", cause);
    }

    /** Reads part of a frame; a failure to read it is the client's, an {@link ApiException} stays a business error. */
    public static <T> T read(Supplier<T> reading) {
        try {
            return reading.get();
        } catch (ApiException rejected) {
            throw rejected;
        } catch (RuntimeException unreadable) {
            throw new InvalidFrame(unreadable);
        }
    }
}
