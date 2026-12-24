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

    ConfigTransfer(GndFullApp app) {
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

    void run(Uri uri, boolean restore) throws Exception {
        File sd = app.control().beginTransfer();
        File temp = null;
        try {
            temp = File.createTempFile("config-", ".zip", app.getCacheDir());
            Properties before = current();
            if (restore) {
                try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("Cannot open backup");
                    ConfigZip.receive(in, temp);
                }
                ConfigZip.restore(sd, temp, this::validate, values -> {
                    try {
                        write(values);
                    } catch (IOException | RuntimeException failure) {
                        write(before);
                        throw failure;
                    }
                });
                app.csvLog().setEnabled(settings.getBoolean("csv_log", true));
                app.refreshMetricsStorage();
            } else {
                ConfigZip.exportTo(sd, before, temp);
                try (OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IOException("Cannot save backup");
                    Files.copy(temp.toPath(), out);
                }
            }
        } finally {
            app.control().endTransfer();
            if (temp != null) temp.delete();
        }
    }
}
