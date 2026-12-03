package com.duofolk.chat.delivery.entity;

/** A turn's retained thinking together with the model that produced it, as a viewer may read it. */
public class ReadableThinkingDO extends TurnThinkingDO {
    private String model;

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }
}
