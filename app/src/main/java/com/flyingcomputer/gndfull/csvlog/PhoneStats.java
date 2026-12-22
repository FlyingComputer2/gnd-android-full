package com.flyingcomputer.gndfull.csvlog;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.app.ActivityManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import com.flyingcomputer.gndfull.transport.SynchClient;
import com.flyingcomputer.gndfull.transport.UsbGroundSession;
import com.flyingcomputer.gndfull.transport.rover.GroundLinkFrame;
import com.flyingcomputer.gndfull.video.VideoMetrics;
import java.util.Locale;

/**
 * The phone's own csv streams, every 2 s on a thread of its own:
 *
 * <ul>
 *   <li>{@code phone_sys_stat}: battery_pct, battery_temp_c, thermal_status, mem_free_kb
 *   <li>{@code phone_krono}: wall_us, time_source, auto_time (every row: the boot_us to wall-clock anchor)
 *   <li>{@code phone_video_stat}: the decoder's counters and the last 1 s window
 *   <li>{@code rov_link_stat}: the ground's 0x4230 link frame (rover -> ground, as the ground
 *       measures it): the cross-check of the boards' own {@code rov_*} streams
 * </ul>
 *
 * The first column of every row (boot_us) is the phone's elapsedRealtime in microseconds; a phone
 * "boot" is an app session.
 */
public final class PhoneStats implements AutoCloseable {
    private static final long PERIOD_MS = 2000;
    private final Context context;
    private final CsvLogService log;
    private final UsbGroundSession session;
    private final Thread thread;
    private volatile boolean running = true;

    public PhoneStats(Context context, CsvLogService log, UsbGroundSession session) {
        this.context = context.getApplicationContext();
        this.log = log;
        this.session = session;
        thread = new Thread(this::run, "csv-phone-stats");
        thread.setDaemon(true);
        thread.start();
    }

    /** Wall clock in microseconds (java.time keeps the platform's sub-millisecond resolution). */
    private static long wallUs() {
        final java.time.Instant now = java.time.Instant.now();
        return now.getEpochSecond() * 1_000_000L + now.getNano() / 1000;
    }

    private static String fixed1(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private void run() {
        while (running) {
            try {
                sample();
            } catch (RuntimeException e) {
                // A sampler must never take the app down.
            }
            try {
                Thread.sleep(PERIOD_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void sample() {
        if (!log.enabled()) {
            return;
        }
        // File sync and retention also run here: without a channel-6 ground (an old one) the
        // boards' datagram handler never calls maintain().
        log.maintain(SystemClock.elapsedRealtime());
        final long bootUs = SystemClock.elapsedRealtimeNanos() / 1000;
        final long nowNanos = System.nanoTime();

        // phone_sys_stat
        Intent battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        String pct = "", temp = "";
        if (battery != null) {
            final int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            final int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            final int t = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            if (level >= 0 && scale > 0) {
                pct = Integer.toString(level * 100 / scale);
            }
            if (t != Integer.MIN_VALUE) {
                temp = fixed1(t / 10.0);
            }
        }
        String thermal = "";
        if (Build.VERSION.SDK_INT >= 29) {
            final PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                thermal = Integer.toString(pm.getCurrentThermalStatus());
            }
        }
        final ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        String mem = "";
        if (am != null) {
            final ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            mem = Long.toString(mi.availMem / 1024);
        }
        log.phoneRow("sys_stat", "boot_us,battery_pct,battery_temp_c,thermal_status,mem_free_kb", false,
                bootUs + "," + pct + "," + temp + "," + thermal + "," + mem);

        // phone_krono: the phone's wall clock, the source of time for the ground once workstream A runs
        int autoTime = -1;
        try {
            autoTime = Settings.Global.getInt(context.getContentResolver(), Settings.Global.AUTO_TIME);
        } catch (Settings.SettingNotFoundException e) {
            // leave empty
        }
        log.phoneRow("krono", "boot_us,wall_us,time_source,auto_time", false,
                bootUs + "," + (wallUs()) + ",phone," + (autoTime < 0 ? "" : autoTime));

        // phone_video_stat and the ground's link frame need a connected session
        final VideoMetrics vm = session.videoMetrics();
        if (vm != null) {
            final VideoMetrics.Snapshot s = vm.snapshot();
            final VideoMetrics.Window w = vm.window(nowNanos);
            final SynchClient clock = session.clock();
            final long delay = clock == null ? -1 : clock.delayUs();
            log.phoneRow("video_stat",
                    "boot_us,rtp_packets,access_units,keyframes,last_rtp_age_ms,fps_win,latency_ms_avg,jitter_ms,"
                            + "rtp_lost_pct_post_fec,sync_delay_us",
                    false,
                    bootUs + "," + s.rtpPackets() + "," + s.accessUnits() + "," + s.keyframes() + ","
                            + s.lastRtpAgeMs() + "," + (w.fps() < 0 ? "" : fixed1(w.fps())) + ","
                            + (w.latencyMs() < 0 ? "" : fixed1(w.latencyMs())) + ","
                            + (w.jitterMs() < 0 ? "" : fixed1(w.jitterMs())) + ","
                            + (w.lossPercent() < 0 ? "" : fixed1(w.lossPercent())) + ","
                            + (delay < 0 ? "" : Long.toString(delay)));
        }
        final GroundLinkFrame g = session.groundLink(nowNanos);
        if (g != null) {
            log.phoneRow("rov_link_stat", "boot_us,rssi_dbm,rx_bytes,rx_packets,rx_lost,link_ms", false,
                    bootUs + "," + (g.rssiDbm == 0 ? "" : Integer.toString(g.rssiDbm)) + "," + g.rxBytes + ","
                            + g.rxPackets + "," + g.rxLost + "," + g.linkMs);
        }
    }

    @Override
    public void close() {
        running = false;
        thread.interrupt();
    }
}
