package com.duofolk.chat.connection;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** A connection's bounded queue of business work, run one task at a time on the shared executor. */
final class BusinessQueue {
    private final Executor executor;
    private final int capacity;
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private int pending;
    private boolean running;

    BusinessQueue(Executor executor, int capacity) {
        this.executor = executor;
        this.capacity = capacity;
    }

    /** False when the connection already has as much work queued as it may. */
    boolean submit(Runnable task) {
        boolean start = false;
        boolean accepted;
        synchronized (this) {
            accepted = pending < capacity;
            if (accepted) {
                tasks.add(task);
                pending++;
                if (!running) {
                    running = true;
                    start = true;
                }
            }
        }
        if (start) {
            try {
                executor.execute(this::drain);
            } catch (RejectedExecutionException shuttingDown) {
                synchronized (this) {
                    running = false;
                }
            }
        }
        return accepted;
    }

    synchronized int pending() {
        return pending;
    }

    synchronized void clear() {
        pending -= tasks.size();
        tasks.clear();
    }

    private void drain() {
        for (; ; ) {
            Runnable task;
            synchronized (this) {
                task = tasks.poll();
                if (task == null) {
                    running = false;
                    return;
                }
            }
            try {
                task.run();
            } finally {
                synchronized (this) {
                    pending--;
                }
            }
        }
    }
}
