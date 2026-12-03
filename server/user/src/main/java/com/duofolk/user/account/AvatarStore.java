package com.duofolk.user.account;

public interface AvatarStore {
    void put(String key, byte[] bytes);

    byte[] get(String key);

    /** Deletes the object; a missing object is not an error. */
    void delete(String key);
}
