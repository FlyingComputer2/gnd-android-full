package com.flyingcomputer.gndfull;

import android.app.Application;
import android.content.Context;
import com.flyingcomputer.gndfull.control.ControlSession;
import com.flyingcomputer.gndfull.csvlog.CsvLogService;
import com.flyingcomputer.gndfull.edgetx.EdgeTxAdapter;
import com.flyingcomputer.gndfull.edgetx.EdgeTxAdapterFactory;

/** Process-scoped EdgeTX session so leaving the activity does not reboot the radio. */
public final class GndFullApp extends Application {
    private ControlSession control;
    private CsvLogService csvLog;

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
     * {@code <external files>/linklog/<yyyyMMdd-HHmmss>/}. The preference {@code csv_log}
     * (default on) in SharedPreferences "settings" turns it off.
     */
    public synchronized CsvLogService csvLog() {
        if (csvLog == null) {
            final android.content.SharedPreferences prefs =
                    getSharedPreferences("settings", MODE_PRIVATE);
            // The phone's own streams use an increasing session number as their boot number.
            final long boot = prefs.getLong("csv_session", 0) + 1;
            prefs.edit().putLong("csv_session", boot).apply();
            java.io.File base = getExternalFilesDir(null);
            if (base == null) {
                base = getFilesDir();
            }
            final String session =
                    new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT)
                            .format(new java.util.Date());
            csvLog =
                    new CsvLogService(
                            new java.io.File(base, "linklog"),
                            session,
                            boot,
                            CsvLogService.DEFAULT_RETENTION_BYTES);
            csvLog.setEnabled(prefs.getBoolean("csv_log", true));
        }
        return csvLog;
    }
}
