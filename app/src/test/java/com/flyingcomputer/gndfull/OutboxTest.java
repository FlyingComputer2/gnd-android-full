package com.flyingcomputer.gndfull;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OutboxTest {
    private static byte[] r(int v) {
        return new byte[] {(byte) v};
    }

    @Test
    public void aStallKeepsOnlyTheNewestSticks() {
        Outbox box = new Outbox(4);
        assertTrue(box.offer(r(100))); // a parameter request must survive
        for (int i = 0; i < 50; i++) {
            box.setLatest(r(i));
        }
        assertArrayEquals(r(49), box.poll());
        assertArrayEquals(r(100), box.poll());
        assertNull(box.poll());
    }

    @Test
    public void blockedDrivingDropsTheWaitingFrameOnly() {
        Outbox box = new Outbox(4);
        box.offer(r(100));
        box.setLatest(r(1));
        box.setLatest(null);
        assertArrayEquals(r(100), box.poll());
        assertNull(box.poll());
    }

    @Test
    public void queueIsBoundedAndInOrder() {
        Outbox box = new Outbox(2);
        assertTrue(box.offer(r(1)));
        assertTrue(box.offer(r(2)));
        assertFalse(box.offer(r(3)));
        assertArrayEquals(r(1), box.poll());
        assertArrayEquals(r(2), box.poll());
        box.offer(r(4));
        box.setLatest(r(5));
        box.clear();
        assertNull(box.poll());
    }
}
