package com.flyingcomputer.gndfull.csvlog;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;

/**
 * The phone's recorder for the csv-logger streams: one {@link CsvLogger} for a session directory
 * ({@code linklog/<session>/}), fed by the boards' datagrams (USB channel 6) and
 * by the phone's own streams. Every call is synchronized: the channel worker, the phone sampler
 * and the UI come from different threads.
 *
 * <p>Retention: {@link #maintain} syncs the open files every few seconds and, every minute,
 * trims the oldest files under the linklog root to {@code retentionBytes}.
 */
public final class CsvLogService {
    /** Rotate each file after this many rows (about a day of a 2 s stream is 43200). */
    public static final int MAX_LINES = 50_000;
    /** Rotate a file before it passes this many bytes. */
    public static final long MAX_BYTES = 4L << 20;
    /** Default cap for all sessions together. */
    public static final long DEFAULT_RETENTION_BYTES = 2L << 30;
    private static final long TRIM_PERIOD_MS = 60_000;

    private volatile File root;
    private final String session;
    private final java.util.Set<File> roots = new java.util.LinkedHashSet<>();
    private final long sessionBoot;
    private final CsvLogger logger;
    private final long retentionBytes;
    private volatile boolean enabled = true;
    private boolean exporting;
    private long lastTrimMs = Long.MIN_VALUE / 2;

    /**
     * @param root the linklog directory
     * @param session the session directory name under it (e.g. 20261222-071500)
     * @param sessionBoot the number the phone's own streams use as their boot number (an app
     *     session); increasing across sessions
     */
    public CsvLogService(File root, String session, long sessionBoot, long retentionBytes) {
        this.root = root;
        this.session = session;
        if (root != null) roots.add(root);
        this.sessionBoot = sessionBoot;
        this.retentionBytes = retentionBytes;
        this.logger = new CsvLogger(root == null ? null : new File(root, session), MAX_LINES, MAX_BYTES);
    }

    public File directory() {
        return root;
    }

    public synchronized void useStorage(File target, File... history) {
        java.util.Collections.addAll(roots, history);
        if (target != null) roots.add(target);
        if (java.util.Objects.equals(root, target)) return;
        logger.changeDirectory(target == null ? null : new File(target, session));
        root = target;
        lastTrimMs = Long.MIN_VALUE / 2;
    }

    private void checkStorage(long errors) {
        if (logger.stats.writeErrors != errors) useStorage(null);
    }

    public boolean enabled() {
        return enabled;
    }

    public void setEnabled(boolean on) {
        enabled = on;
    }

    public long sessionBoot() {
        return sessionBoot;
    }

    /** A board's datagram (USB channel 6). */
    public synchronized void onDatagram(byte[] data) {
        if (enabled && root != null) {
            long before = logger.stats.writeErrors;
            logger.onDatagram(data, data.length);
            checkStorage(before);
        }
    }

    /** A row of a phone stream (device "phone"); bootUs = SystemClock.elapsedRealtimeNanos() / 1000. */
    public synchronized void phoneRow(String name, String header, boolean onChange, String row) {
        if (enabled && root != null) {
            long before = logger.stats.writeErrors;
            logger.localRow(name, sessionBoot, header, onChange, row);
            checkStorage(before);
        }
    }

    public synchronized CsvLogger.Stats stats() {
        final CsvLogger.Stats s = new CsvLogger.Stats();
        s.datagrams = logger.stats.datagrams;
        s.rows = logger.stats.rows;
        s.snapshotsSkipped = logger.stats.snapshotsSkipped;
        s.badDatagrams = logger.stats.badDatagrams;
        s.rowsBeforeHeader = logger.stats.rowsBeforeHeader;
        s.writeErrors = logger.stats.writeErrors;
        s.rotations = logger.stats.rotations;
        s.filesOpened = logger.stats.filesOpened;
        s.headers = logger.stats.headers;
        return s;
    }

    /** Call about once a second with a monotonic ms clock. */
    public synchronized void maintain(long nowMs) {
        long before = logger.stats.writeErrors;
        logger.maintain(nowMs);
        checkStorage(before);
        if (root != null && !exporting && nowMs - lastTrimMs >= TRIM_PERIOD_MS) {
            lastTrimMs = nowMs;
            logger.trim(root, retentionBytes);
        }
    }

    /** Only called for the app-specific linklog directories used by older builds. */
    public int deleteLegacyLogs(java.util.List<File> folders) throws IOException {
        synchronized (this) {
            if (exporting) throw new IOException("Another metrics operation is running");
            if (folders.contains(root)) throw new IOException("Cannot delete active logs");
            exporting = true;
        }
        try {
            return new MetricsArchive(folders, this).deleteLogs();
        } finally {
            synchronized (this) {
                exporting = false;
            }
        }
    }

    public interface Destination {
        OutputStream open() throws IOException;
    }

    /** Run on a worker thread. Pause retention only, never the incoming streams. */
    public int exportZip(Destination destination) throws IOException {
        java.util.List<File> snapshot;
        synchronized (this) {
            snapshot = new java.util.ArrayList<>(roots);
            if (exporting) throw new IOException("Another metrics operation is running");
            exporting = true;
        }
        try {
            return new MetricsArchive(snapshot, this).write(destination);
        } finally {
            synchronized (this) {
                exporting = false;
            }
        }
    }

    public synchronized void close() {
        logger.close();
    }
}
