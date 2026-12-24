package com.flyingcomputer.gndfull;

import java.util.ArrayDeque;

/**
 * One channel's unsent records: a bounded queue, plus one slot for state that only matters while
 * current (RC sticks). A newer latest record replaces the unsent one, so a USB stall never replays
 * old stick positions. Not thread safe: UsbProxy guards it with its state lock.
 */
final class Outbox {
    private final int capacity;
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private byte[] latest;

    Outbox(int capacity) { this.capacity = capacity; }

    /** False when full. */
    boolean offer(byte[] record) {
        if (queue.size() >= capacity) return false;
        queue.add(record);
        return true;
    }

    /** Null drops the unsent latest record. */
    void setLatest(byte[] record) { latest = record; }

    /** The latest record first, then the queue in order; null when empty. */
    byte[] poll() {
        byte[] r = latest;
        if (r == null) return queue.poll();
        latest = null;
        return r;
    }

    void clear() {
        queue.clear();
        latest = null;
    }
}
