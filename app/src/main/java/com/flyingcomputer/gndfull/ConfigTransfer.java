package com.flyingcomputer.gndfull;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import com.flyingcomputer.gndfull.switches.SwitchConfig;
import com.flyingcomputer.gndfull.ui.SwitchConfigDialog;
import java.io.*;
import java.nio.file.Files;
import java.util.Properties;

final class ConfigTransfer {
    private final GndFullApp app;
    private final SharedPreferences settings;

    ConfigTransfer(GndFullApp app, java.util.function.Consumer<String> status) {
        this.status = status;
        this.app = app;
        settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    private Properties current() {
        Properties p = new Properties();
        p.setProperty("slots", SwitchConfigDialog.load(app).encode());
        p.setProperty("metrics_volume", settings.getString("metrics_volume", "auto"));
        for (String key : new String[]{"csv_log", "video_first"})
            p.setProperty(key, Boolean.toString(settings.getBoolean(key, true)));
        return p;
    }

    private void validate(Properties p) throws IOException {
        String slots = p.getProperty("slots");
        String volume = p.getProperty("metrics_volume", "");
        if (!SwitchConfig.decode(slots).encode().equals(slots)
                || !(volume.equals("auto") || volume.equals("phone") || volume.startsWith("/storage/"))
                || !p.getProperty("csv_log", "").matches("true|false")
                || !p.getProperty("video_first", "").matches("true|false"))
            throw new IOException("Invalid GND settings");
    }

    private void write(Properties p) throws IOException {
        if (!app.getSharedPreferences("switches", Context.MODE_PRIVATE).edit()
                    .putString("slots", p.getProperty("slots")).commit()
                || !settings.edit().putString("metrics_volume", p.getProperty("metrics_volume"))
                    .putBoolean("csv_log", Boolean.parseBoolean(p.getProperty("csv_log")))
                    .putBoolean("video_first", Boolean.parseBoolean(p.getProperty("video_first"))).commit())
            throw new IOException("Cannot save GND settings");
    }

    private final android.os.CancellationSignal signal = new android.os.CancellationSignal();
    private volatile InputStream reading;
    private boolean applying, cancelled;
    private volatile String stage = "Opening ZIP";
    private volatile long lastUpdate = android.os.SystemClock.elapsedRealtime();
    long idleMs() { return android.os.SystemClock.elapsedRealtime() - lastUpdate; }
    private final java.util.function.Consumer<String> status;

    boolean cancel() {
        synchronized (this) {
            if (applying || cancelled) return false;
            cancelled = true;
        }
        new Thread(() -> {
            signal.cancel();
            InputStream in = reading;
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }, "cancel-config-read").start();
        return true;
    }

    synchronized boolean cancelled() { return cancelled; }
    String stage() { return stage; }

    private synchronized void report(String phase, int done, int total) throws IOException {
        if (cancelled) throw new InterruptedIOException("Cancelled");
        if (done < 0) applying = true;
        long now = android.os.SystemClock.elapsedRealtime();
        if (done < 0 || now - lastUpdate >= 120 || (done == total && total > 0) || (done == 0 && !stage.equals(phase))) {
            lastUpdate = now;
            stage = phase + (done > 0 ? " · " + done + (total > 0 ? " / " + total : "") : "");
            status.accept(stage);
        }
    }

    private File lockRadio() throws Exception {
        File sd;
        try {
            sd = app.control().beginTransfer();
        } catch (java.util.concurrent.TimeoutException timeout) {
            throw new IOException("EdgeTX did not stop within 30 seconds. No files were changed.", timeout);
        }
        return sd;
    }

    void run(Uri uri, boolean restore) throws Exception {
        File sd = null;
        File temp = null;
        try {
            temp = File.createTempFile("config-", ".zip", app.getCacheDir());
            if (restore) {
                report("Opening ZIP", 0, 0);
                try (android.content.res.AssetFileDescriptor fd =
                        app.getContentResolver().openAssetFileDescriptor(uri, "r", signal)) {
                    if (fd == null) throw new IOException("Cannot open backup");
                    try (InputStream in = fd.createInputStream()) {
                        reading = in;
                        report("Reading ZIP", 0, 0);
                        ConfigZip.receive(in, temp, this::report);
                    } finally { reading = null; }
                }
                report("Waiting for EdgeTX to turn off", 0, 0);
                sd = lockRadio();
                Properties before = current();
                ConfigZip.restore(sd, temp, this::validate, values -> {
                    try {
                        write(values);
                    } catch (IOException | RuntimeException failure) {
                        write(before);
                        throw failure;
                    }
                }, this::report);
                app.csvLog().setEnabled(settings.getBoolean("csv_log", true));
                app.refreshMetricsStorage();
            } else {
                sd = lockRadio();
                ConfigZip.exportTo(sd, current(), temp);
                try (OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IOException("Cannot save backup");
                    Files.copy(temp.toPath(), out);
                }
            }
        } finally {
            if (sd != null) app.control().endTransfer();
            if (temp != null) temp.delete();
        }
    }
}
