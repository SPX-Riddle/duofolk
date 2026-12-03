package com.duofolk.common.data;

public enum WorkerSegment {
    USER(0, 127),
    ADMIN(128, 191),
    CHAT(512, 1023);

    private final int min;
    private final int max;

    WorkerSegment(int min, int max) {
        this.min = min;
        this.max = max;
    }

    public boolean contains(int workerId) {
        return workerId >= min && workerId <= max;
    }

    public int min() {
        return min;
    }

    public int max() {
        return max;
    }
}
