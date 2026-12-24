package com.flyingcomputer.gndfull.control;

import static org.junit.Assert.assertEquals;

import com.flyingcomputer.gndfull.edgetx.EdgeTxAdapter;
import com.flyingcomputer.gndfull.edgetx.EdgeTxInputSnapshot;
import com.flyingcomputer.gndfull.edgetx.EdgeTxKey;
import com.flyingcomputer.gndfull.edgetx.EdgeTxTouchSink;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** Like the wasm adapter, takes no input while the radio is off. */
public final class ControlSessionPowerOffTest {
    private static final class Recorder implements EdgeTxAdapter, EdgeTxTouchSink {
        final List<String> log = new CopyOnWriteArrayList<>();
        private volatile boolean running;

        private void input(String what) { if (running) log.add(what); }

        @Override public void start() { running = true; log.add("on"); }
        @Override public void stop() { running = false; log.add("off"); }
        @Override public void submitInput(EdgeTxInputSnapshot input) {}
        @Override public void keyDown(EdgeTxKey key) { input("+" + key); }
        @Override public void keyUp(EdgeTxKey key) { input("-" + key); }
        @Override public void trimDown(int trim) { input("+trim" + trim); }
        @Override public void trimUp(int trim) { input("-trim" + trim); }
        @Override public void touchDown(int x, int y) { input("+touch"); }
        @Override public void touchUp() { input("-touch"); }
        @Override public LcdMetadata lcdMetadata() { return new LcdMetadata(1, 1, 2, 1); }
        @Override public byte[] copyLcdFrameRgb565() { return new byte[2]; }
        @Override public int[] copyMixedOutputs() { return new int[16]; }
        @Override public Status status() { return new Status(running, ""); }
        @Override public void close() {}
    }

    private static void waitFor(Recorder radio, String last) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!radio.log.contains(last) && System.nanoTime() < end) Thread.sleep(5);
    }

    @Test public void heldInputsAreReleasedBeforePowerOff() throws Exception {
        Recorder radio = new Recorder();
        ControlSession session = new ControlSession(radio);
        try {
            session.keyEvent(EdgeTxKey.SYS, true);
            session.keyEvent(EdgeTxKey.SYS, false);
            session.keyEvent(EdgeTxKey.ENTER, true);
            session.trimEvent(3, true);
            session.touchDown(1, 1);
            session.setRadioPower(false);
            session.keyEvent(EdgeTxKey.ENTER, false); // the finger lifts: EdgeTX is off
            waitFor(radio, "off");
            assertEquals(
                    List.of("on", "+SYS", "-SYS", "+ENTER", "+trim3", "+touch",
                            "-ENTER", "-trim3", "-touch", "off"),
                    radio.log);
        } finally { session.close(); }
    }
}
