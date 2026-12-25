package com.flyingcomputer.gndfull.csvlog;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.LongSupplier;

/**
 * The CLI tab's transcript as a phone stream: {@code phone_cli.<boot>.log.<NNN>}, one row per
 * line of text, so it is exported, rotated and trimmed with the other metrics.
 *
 * <p>Rows are written on {@code writer}, never on the caller: {@link CsvLogService} syncs to
 * storage under its lock, and a UI thread waiting for that would miss the RC heartbeat.
 */
public final class CliLog {
    /** Typed by the user. */
    public static final String COMMAND = "cmd";
    /** Came back from the console. */
    public static final String REPLY = "reply";
    /** Printed by the app itself (not sent, no reply, help). */
    public static final String APP = "app";

    static final String STREAM = "cli";
    static final String HEADER = "boot_us,console,kind,text";

    private final CsvLogService log;
    private final Executor writer;
    private final LongSupplier bootUs;

    /** @param bootUs the clock of the phone's other streams (elapsedRealtime in microseconds) */
    public CliLog(CsvLogService log, Executor writer, LongSupplier bootUs) {
        this.log = log;
        this.writer = writer;
        this.bootUs = bootUs;
    }

    /** Any thread; the time is taken here, the write happens later. */
    public void record(String console, String kind, String text) {
        final String prefix = bootUs.getAsLong() + "," + console + "," + kind + ",";
        try {
            writer.execute(() -> {
                try {
                    write(prefix, text);
                } catch (RuntimeException e) {
                    // Uncaught on the writer thread, this would close the app.
                }
            });
        } catch (RejectedExecutionException e) {
            // Logging must never take the console down.
        }
    }

    private void write(String prefix, String text) {
        final String[] lines = text.split("\\r?\\n", -1);
        int n = lines.length;
        // A trailing newline adds no empty row (as on screen).
        if (n > 1 && lines[n - 1].isEmpty()) n--;
        for (int i = 0; i < n; i++) {
            log.phoneRow(STREAM, HEADER, false, prefix + quote(lines[i]));
        }
    }

    /** Always quoted, control characters as spaces: one record is always one line of the file. */
    static String quote(String s) {
        final StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            if (c == '"') b.append('"');
            b.append(Character.isISOControl(c) ? ' ' : c);
        }
        return b.append('"').toString();
    }
}
