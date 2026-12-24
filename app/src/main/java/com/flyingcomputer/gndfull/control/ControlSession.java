package com.flyingcomputer.gndfull.control;

import com.flyingcomputer.gndfull.crsf.CrsfRcChannels;
import com.flyingcomputer.gndfull.crsf.CrsfStreamParser;
import com.flyingcomputer.gndfull.crsf.RoverCrossfireTelemetry;
import com.flyingcomputer.gndfull.edgetx.EdgeTxAdapter;
import com.flyingcomputer.gndfull.edgetx.EdgeTxInputSnapshot;
import com.flyingcomputer.gndfull.edgetx.EdgeTxKey;
import android.util.Log;
import com.flyingcomputer.gndfull.edgetx.WasmEdgeTxAdapter;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Owns EdgeTX lifecycle and publishes the latest output snapshot. */
public final class ControlSession implements AutoCloseable {
    private final ExecutorService loop = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "edgetx-owner");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService tick =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "edgetx-tick");
                t.setDaemon(true);
                return t;
            });
    private final EdgeTxAdapter adapter;
    private final AtomicReference<EdgeTxInputSnapshot> pending =
            new AtomicReference<>(EdgeTxInputSnapshot.neutral());
    private volatile DrivingState state = DrivingState.INACTIVE;
    private volatile int[] lastOutputs = new int[16];
    private volatile boolean menuBlocksDriving;
    private volatile boolean interactive = true;

    /** Independent of menu state so reconnects and dialog dismissal cannot enable background RC. */
    public void setInteractive(boolean active) {
        interactive = active;
        if (!active) disarm();
    }
    private volatile boolean linkHold;
    private volatile boolean radioPowered = true;
    private volatile ScheduledFuture<?> refresh;
    private final AtomicBoolean tickQueued = new AtomicBoolean();
    /** Last {@link #uiHeartbeat}; 0 = not monitored yet. */
    private volatile long uiBeatNanos;
    /**
     * Sticks and the menu live on the UI thread. When it hangs, neither a release nor "menu open"
     * gets through, so past this the last stick position is no longer sent.
     */
    static final long UI_STALL_NANOS = TimeUnit.MILLISECONDS.toNanos(300);
    /** Pressed in EdgeTX right now; owner thread only. */
    private final Set<EdgeTxKey> heldKeys = EnumSet.noneOf(EdgeTxKey.class);
    private final Set<Integer> heldTrims = new HashSet<>();
    private boolean heldTouch;
    /** EdgeTX external module (CRSF) output; owner thread only. */
    private final CrsfStreamParser crsfOut = new CrsfStreamParser();
    private volatile CrsfRcChannels lastCrsf;
    private volatile long extTxBytes;
    private volatile long extRxPushes;
    private volatile long extRxRejected;
    private volatile long deviceInfoSent;
    private volatile Runnable crsfListener;

    public ControlSession(EdgeTxAdapter adapter) {
        this.adapter = adapter;
        loop.execute(
                () -> {
                    try {
                        adapter.start();
                        refreshOutputs();
                    } catch (Exception e) {
                        Log.e("ControlSession", "EdgeTX start failed", e);
                        if (adapter instanceof WasmEdgeTxAdapter wasm) {
                            wasm.noteStartFailure(e.getMessage());
                        }
                    }
                });
        refresh =
                tick.scheduleAtFixedRate(
                        () -> {
                            // One tick queued at a time: a slow start or stop must not leave a
                            // backlog that delays the inputs behind it.
                            if (!tickQueued.compareAndSet(false, true)) {
                                return;
                            }
                            loop.execute(
                                    () -> {
                                        tickQueued.set(false);
                                        if (adapter instanceof WasmEdgeTxAdapter wasm) {
                                            if (wasm.pump()) {
                                                adapter.submitInput(pending.get());
                                            }
                                            drainExternalModule(wasm);
                                        }
                                        refreshOutputs();
                                    });
                        },
                        20,
                        20,
                        TimeUnit.MILLISECONDS);
    }

    public DrivingState state() {
        DrivingState current = state;
        if (current == DrivingState.FAILSAFE) return current;
        return interactive && radioPowered && !menuBlocksDriving && uiAlive()
                ? current
                : DrivingState.INACTIVE;
    }

    /** The UI thread runs this every 50 ms while an activity exists. */
    public void uiHeartbeat() {
        long now = System.nanoTime();
        uiBeatNanos = now == 0 ? 1 : now;
    }

    private boolean uiAlive() {
        long beat = uiBeatNanos;
        return beat == 0 || System.nanoTime() - beat < UI_STALL_NANOS;
    }

    public boolean radioPowered() {
        return radioPowered;
    }

    /** Pause host audio when the UI is in the background; do not reboot EdgeTX. */
    public void setForeground(boolean foreground) {
        if (adapter instanceof WasmEdgeTxAdapter wasm) {
            wasm.setForeground(foreground);
        }
    }

    public boolean menuBlocksInput() {
        return menuBlocksDriving || !interactive;
    }

    private boolean transferring;

    /** Serialize with queued power-off and prevent power-on until file access finishes. */
    public java.io.File beginTransfer() throws Exception {
        synchronized (this) {
            if (transferring || radioPowered) throw new java.io.IOException("Turn PWR off first");
            transferring = true;
        }
        try {
            java.io.File sd = loop.submit(() -> adapter.radioPowered() ? null : adapter.sdDirectory())
                    .get(30, TimeUnit.SECONDS);
            if (sd == null || !sd.isDirectory()) throw new java.io.IOException("EdgeTX SD unavailable");
            return sd;
        } catch (Exception failure) {
            endTransfer();
            throw failure;
        }
    }

    public synchronized void endTransfer() { transferring = false; }

    public synchronized void setRadioPower(boolean on) throws Exception {
        if (transferring) throw new java.io.IOException("Configuration transfer in progress");
        if (on == radioPowered) {
            return;
        }
        radioPowered = on;
        loop.execute(
                () -> {
                    try {
                        if (on) {
                            adapter.radioPowerOn();
                            // EdgeTX boots with all switches up; match the on-screen tiles.
                            adapter.submitInput(pending.get());
                            refreshOutputs();
                        } else {
                            releaseHeld();
                            adapter.radioPowerOff();
                            publishNeutral();
                            state = DrivingState.INACTIVE;
                        }
                    } catch (Exception e) {
                        Log.e("ControlSession", "radio power failed", e);
                        radioPowered = !on;
                        if (adapter instanceof WasmEdgeTxAdapter wasm) {
                            wasm.noteStartFailure(e.getMessage());
                        }
                    }
                });
    }

    /**
     * EdgeTX keeps its key states across a power cycle and takes no input while off, so a release
     * after PWR off would be lost: let go of everything while it still runs.
     */
    private void releaseHeld() {
        for (EdgeTxKey key : heldKeys) adapter.keyUp(key);
        heldKeys.clear();
        for (int trim : heldTrims) adapter.trimUp(trim);
        heldTrims.clear();
        if (heldTouch && adapter instanceof com.flyingcomputer.gndfull.edgetx.EdgeTxTouchSink touch) {
            touch.touchUp();
        }
        heldTouch = false;
    }

    public void touchDown(int x, int y) {
        if (!radioPowered || menuBlocksDriving) {
            return;
        }
        loop.execute(
                () -> {
                    if (adapter instanceof com.flyingcomputer.gndfull.edgetx.EdgeTxTouchSink touch) {
                        heldTouch = true;
                        touch.touchDown(x, y);
                    }
                });
    }

    public void touchUp() {
        if (!radioPowered) {
            return;
        }
        loop.execute(
                () -> {
                    heldTouch = false;
                    if (adapter instanceof com.flyingcomputer.gndfull.edgetx.EdgeTxTouchSink touch) {
                        touch.touchUp();
                    }
                });
    }

    public void setMenuOpen(boolean open) {
        menuBlocksDriving = open;
        if (open) {
            state = DrivingState.INACTIVE;
            disarm();
        } else if (state == DrivingState.INACTIVE || state == DrivingState.FAILSAFE) {
            state = DrivingState.READY;
        }
        syncHardwareInput();
    }

    /**
     * CLI mode: driving stays blocked ({@link #setMenuOpen}), but the RC link keeps sending
     * disarmed hold frames (steering centre, throttle 0) so the rover's RC loss, and with it the
     * link statistics EdgeTX shows as telemetry, stay live.
     */
    public void setLinkHold(boolean hold) {
        linkHold = hold;
    }

    public boolean linkHold() {
        return linkHold;
    }

    public void requestArm() {
        if (!interactive || !radioPowered || menuBlocksDriving || state == DrivingState.FAILSAFE) {
            return;
        }
        state = DrivingState.ARMED;
    }

    /** Rover-side state only: EdgeTX keeps the operator's inputs (the bridge calls this each tick). */
    public void disarm() {
        if (state == DrivingState.ARMED) {
            state = DrivingState.READY;
        }
    }

  /**
   * Pushes stick/switch state into EdgeTX. FAILSAFE and the app hamburger gate rover output only,
   * not the virtual radio: a stick released while the menu is open is centred in EdgeTX at once,
   * so nothing stale is left to send when the menu closes.
   */
    public void publishInput(EdgeTxInputSnapshot snapshot) {
        pending.set(snapshot);
        if (!radioPowered) {
            publishNeutral();
            return;
        }
        syncHardwareInput(snapshot);
    }

    public void keyEvent(EdgeTxKey key, boolean down) {
        loop.execute(
                () -> {
                    if (down) {
                        heldKeys.add(key);
                        adapter.keyDown(key);
                    } else {
                        heldKeys.remove(key);
                        adapter.keyUp(key);
                    }
                    refreshOutputs();
                });
    }

    public void rotaryEvent(int steps) {
        loop.execute(
                () -> {
                    adapter.rotaryEncoder(steps);
                    refreshOutputs();
                });
    }

    public void trimEvent(int trimIndex, boolean down) {
        loop.execute(
                () -> {
                    if (down) {
                        heldTrims.add(trimIndex);
                        adapter.trimDown(trimIndex);
                    } else {
                        heldTrims.remove(trimIndex);
                        adapter.trimUp(trimIndex);
                    }
                    refreshOutputs();
                });
    }

    public int[] lastOutputs() {
        return lastOutputs.clone();
    }

    public EdgeTxAdapter adapter() {
        return adapter;
    }

    /**
     * A (re)connected ground resumes driving the way a radio dropout does: no arm-switch cycle.
     * The rover is the safety gate: it leaves its own failsafe (or arms) only with the throttle at
     * neutral. FAILSAFE here therefore only means "no USB" (nothing can be sent then anyway).
     * Before, FAILSAFE stayed latched until the arm switch was seen off, so any USB session
     * restart (ground reboot or re-enumeration, app back from the background) needed a rearm.
     */
    public void onUsbConnected() {
        if (!menuBlocksDriving) {
            state = DrivingState.READY;
        }
    }

    /** USB gone: nothing reaches the rover, which fails safe on its own RC timeout. */
    public void onUsbDisconnected() {
        state = DrivingState.FAILSAFE;
    }

    private void syncHardwareInput() {
        syncHardwareInput(pending.get());
    }

    private void syncHardwareInput(EdgeTxInputSnapshot snapshot) {
        if (!radioPowered) {
            return;
        }
        loop.execute(
                () -> {
                    adapter.submitInput(snapshot);
                    refreshOutputs();
                });
    }

    /**
     * Newest CRSF RC channels frame EdgeTX sent to its external module (External RF = CRSF), or
     * null if none yet. Check {@link CrsfRcChannels#receivedNanos} for staleness.
     */
    public CrsfRcChannels lastCrsf() {
        return lastCrsf;
    }

    /** Called on the EdgeTX owner thread right after a new CRSF frame is drained; keep it short. */
    public void setCrsfListener(Runnable listener) {
        crsfListener = listener;
    }

    /** Feeds CRSF telemetry bytes to EdgeTX's external module, as if from the module. */
    public void pushExternalModuleRx(byte[] frames) {
        if (frames == null || frames.length == 0 || !radioPowered) {
            return;
        }
        loop.execute(
                () -> {
                    if (adapter instanceof WasmEdgeTxAdapter wasm) {
                        if (wasm.pushExternalModuleRx(frames)) {
                            extRxPushes++;
                        } else {
                            extRxRejected++;
                        }
                    }
                });
    }

    /** One line for logcat: external module bytes, CRSF frames and telemetry pushes. */
    public String crsfStats() {
        return "ext_tx_bytes=" + extTxBytes
                + " crsf_rc=" + crsfOut.rcFrames()
                + " crsf_crc_err=" + crsfOut.crcErrors()
                + " pings=" + crsfOut.pings()
                + " device_info_sent=" + deviceInfoSent
                + " ext_rx_push=" + extRxPushes
                + " ext_rx_rejected=" + extRxRejected;
    }

    private void drainExternalModule(WasmEdgeTxAdapter wasm) {
        byte[] out = wasm.readExternalModuleTx();
        extTxBytes += out.length;
        CrsfRcChannels rc = crsfOut.feed(out, System.nanoTime());
        if (rc != null) {
            lastCrsf = rc;
            Runnable l = crsfListener;
            if (l != null) {
                l.run();
            }
        }
        // Act as the module: answer EdgeTX's device ping, or it never sends channels.
        if (crsfOut.takePing() && wasm.pushExternalModuleRx(RoverCrossfireTelemetry.deviceInfo())) {
            deviceInfoSent++;
        }
    }

    private void publishNeutral() {
        loop.execute(
                () -> {
                    adapter.submitInput(EdgeTxInputSnapshot.neutral());
                    refreshOutputs();
                });
    }

    private void refreshOutputs() {
        lastOutputs = adapter.copyMixedOutputs();
    }

    @Override
    public void close() {
        if (refresh != null) {
            refresh.cancel(true);
        }
        tick.shutdownNow();
        loop.execute(
                () -> {
                    adapter.stop();
                    adapter.close();
                });
        loop.shutdownNow();
    }
}
