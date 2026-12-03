package com.duofolk.chat.attachment.entity;

/** A downloadable attachment reference joined with the key of its stored object. */
public class StoredAttachmentDO {
    private String name;
    private String mimeType;
    private String objectKey;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getMimeType() {
        return mimeType;
    }

    public void setMimeType(String mimeType) {
        this.mimeType = mimeType;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public void setObjectKey(String objectKey) {
        this.objectKey = objectKey;
    }
}
