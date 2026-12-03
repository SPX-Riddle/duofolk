package com.duofolk.chat.connection;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;

/** Byte/frame limits include JSON escaping. Only ephemeral stream fragments may be shed. */
public final class OutboundBuffer {
    private record Item(String text, boolean stream, int bytes) {}

    private final ArrayDeque<Item> queue = new ArrayDeque<>();
    private final Runnable dropped;
    private int bytes;

    public OutboundBuffer() {
        this(() -> {});
    }

    public OutboundBuffer(Runnable dropped) {
        this.dropped = dropped;
    }

    public synchronized boolean offer(String text, boolean stream) {
        int length = text.getBytes(StandardCharsets.UTF_8).length;
        if (queue.size() >= 256 || bytes + length > 1048576) {
            var iterator = queue.iterator();
            while (iterator.hasNext() && (queue.size() >= 256 || bytes + length > 1048576)) {
                var value = iterator.next();
                if (value.stream()) {
                    bytes -= value.bytes();
                    iterator.remove();
                    dropped.run();
                }
            }
        }
        if (queue.size() >= 256 || bytes + length > 1048576) {
            dropped.run();
            return stream;
        }
        queue.add(new Item(text, stream, length));
        bytes += length;
        return true;
    }

    public synchronized String poll() {
        var value = queue.poll();
        if (value == null) {
            return null;
        }
        bytes -= value.bytes();
        return value.text();
    }

    public synchronized int size() {
        return queue.size();
    }
}
