package com.duofolk.user.account.model;

/** Who may register, as set by {@code duofolk.registration-mode}. */
public enum RegistrationMode {
    OPEN("open"),
    INVITE("invite"),
    CLOSED("closed");

    private final String value;

    RegistrationMode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static RegistrationMode from(String value) {
        for (RegistrationMode item : values()) {
            if (item.value.equals(value)) {
                return item;
            }
        }
        return null;
    }
}
