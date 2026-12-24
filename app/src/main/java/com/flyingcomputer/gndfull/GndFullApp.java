package com.flyingcomputer.gndfull;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import com.flyingcomputer.gndfull.control.ControlSession;
import com.flyingcomputer.gndfull.csvlog.CliLog;
import com.flyingcomputer.gndfull.csvlog.CsvLogService;
import com.flyingcomputer.gndfull.edgetx.EdgeTxAdapter;
import com.flyingcomputer.gndfull.edgetx.EdgeTxAdapterFactory;

/** Process-scoped EdgeTX session so leaving the activity does not reboot the radio. */
public final class GndFullApp extends Application {
    private ControlSession control;
    private CsvLogService csvLog;
    private CliLog cliLog;

    public static GndFullApp from(Context context) {
        return (GndFullApp) context.getApplicationContext();
    }

    public synchronized ControlSession control() {
        if (control == null) {
            EdgeTxAdapter adapter = EdgeTxAdapterFactory.createAuto(this);
            control = new ControlSession(adapter);
        }
        return control;
    }

    /**
     * The csv-logger recorder for this app session: files under
     * {@code linklog/<yyyyMMdd-HHmmss>/}. The preference {@code csv_log}
     * (default on) in SharedPreferences "settings" turns it off.
     */
    public synchronized CsvLogService csvLog() {
        if (csvLog == null) {
            final android.content.SharedPreferences prefs =
                    getSharedPreferences("settings", MODE_PRIVATE);
            // The phone's own streams use an increasing session number as their boot number.
            final long boot = prefs.getLong("csv_session", 0) + 1;
            prefs.edit().putLong("csv_session", boot).apply();
            final String session =
                    new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT)
                            .format(new java.util.Date());
            csvLog =
                    new CsvLogService(
                            null,
                            session,
                            boot,
                            CsvLogService.DEFAULT_RETENTION_BYTES);
            refreshMetricsStorage();
            csvLog.setEnabled(prefs.getBoolean("csv_log", true));
        }
        return csvLog;
    }

    /** The CLI tab's transcript, in the same session folder and ZIP as the metrics. */
    public synchronized CliLog cliLog() {
        if (cliLog == null) {
            cliLog = new CliLog(
                    csvLog(),
                    java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                        Thread t = new Thread(r, "cli-log");
                        t.setDaemon(true);
                        return t;
                    }),
                    () -> android.os.SystemClock.elapsedRealtimeNanos() / 1000);
        }
        return cliLog;
    }

    private List<File> legacyMetricsFolders() {
        List<File> folders = new ArrayList<>();
        folders.add(new File(getFilesDir(), "linklog"));
        File external = getExternalFilesDir(null);
        if (external != null) folders.add(new File(external, "linklog"));
        return folders;
    }

    public synchronized void refreshMetricsStorage() {
        if (csvLog == null) return;
        List<File> locations = legacyMetricsFolders();
        File chosen = null;
        if (Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()) {
            File shared = new File(AppStorage.publicRoot(), "linklog");
            locations.add(shared);
            if (AppStorage.canUseDirectory(shared)) chosen = shared;
            if (Build.VERSION.SDK_INT >= 30) {
                StorageManager manager = getSystemService(StorageManager.class);
                String selected = getSharedPreferences("settings", MODE_PRIVATE)
                        .getString("metrics_volume", "auto");
                boolean picked = false;
                for (StorageVolume volume : manager.getStorageVolumes()) {
                    File dir = volume.getDirectory();
                    if (!volume.isRemovable() || dir == null
                            || !Environment.MEDIA_MOUNTED.equals(volume.getState())) continue;
                    File card = new File(dir, Environment.DIRECTORY_DOWNLOADS + "/FlyingComputer/linklog");
                    if (card.isDirectory()) locations.add(card);
                    if (!picked && ("auto".equals(selected) || dir.getPath().equals(selected))
                            && AppStorage.canUseDirectory(card)) {
                        chosen = card;
                        picked = true;
                    }
                }
            }
        }
        csvLog.useStorage(chosen, locations.toArray(new File[0]));
    }
}
