package com.duofolk.chat.attachment;

import java.io.InputStream;
import java.nio.file.Path;

public interface AttachmentObjects {
    void put(String key, Path file);

    InputStream get(String key);

    void delete(String key);
}
