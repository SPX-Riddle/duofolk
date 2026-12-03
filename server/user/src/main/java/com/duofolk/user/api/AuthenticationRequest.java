package com.duofolk.user.api;

/** Internal-only request; never include the credential in logs. */
public record AuthenticationRequest(String kind, String credential, boolean active, boolean httpRequest) {
    public AuthenticationRequest(String kind, String credential) {
        this(kind, credential, false, false);
    }

    public AuthenticationRequest(String kind, String credential, boolean active) {
        this(kind, credential, active, false);
    }

    @Override
    public String toString() {
        return "AuthenticationRequest[kind=" + kind + ", credential=redacted]";
    }
}
