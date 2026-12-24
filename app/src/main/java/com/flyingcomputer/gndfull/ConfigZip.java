package com.flyingcomputer.gndfull;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

/** Portable GND preferences and the complete active simulator SD tree. */
public final class ConfigZip {
    private static final String META = "gnd.properties", SD = "edgetx/sd/";
    private static final long MAX = 2L << 30;
    private static final int COUNT = 50000;
    interface Progress {
        void update(String stage, int done, int total) throws IOException;
    }
    private static final Progress SILENT = (stage, done, total) -> {};

    interface Apply { void run(Properties values) throws IOException; }

    private static File[] children(File dir) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("Cannot read " + dir.getName());
        return files;
    }

    private static void check(String path) throws IOException {
        if (path.length() > 2048 || path.contains("\\") || path.indexOf(0) >= 0)
            throw new IOException("Invalid SD path");
        String[] parts = path.split("/", -1);
        if (parts.length > 64) throw new IOException("SD path too deep");
        for (String part : parts)
            if (part.isEmpty() || part.equals(".") || part.equals(".."))
                throw new IOException("Unsafe SD path");
    }

    private static final class Budget {
        int entries;
        long bytes;
        final byte[] buffer = new byte[65536];
        void entry() throws IOException {
            if (++entries > COUNT) throw new IOException("Too many files");
        }
        void copy(InputStream in, OutputStream out, ZipEntry expected) throws IOException {
            CRC32 crc = new CRC32();
            int n;
            long size = 0;
            while ((n = in.read(buffer)) != -1) {
                if (n == 0) throw new IOException("No data returned by file provider");
                size += n;
                bytes += n;
                if (bytes > MAX || (expected != null && size > expected.getSize()))
                    throw new IOException("Backup exceeds size limit");
                out.write(buffer, 0, n);
                crc.update(buffer, 0, n);
            }
            if (expected != null && (size != expected.getSize() || crc.getValue() != expected.getCrc()))
                throw new IOException("Damaged ZIP entry");
        }
    }

    private static void pack(File dir, String prefix, ZipOutputStream out, Budget b) throws IOException {
        for (File f : children(dir)) {
            String path = prefix + f.getName();
            check(path);
            if (Files.isSymbolicLink(f.toPath())) throw new IOException("Linked files unsupported");
            boolean folder = f.isDirectory();
            b.entry();
            out.putNextEntry(new ZipEntry(SD + path + (folder ? "/" : "")));
            if (!folder) {
                try (InputStream in = new FileInputStream(f)) { b.copy(in, out, null); }
            }
            out.closeEntry();
            if (folder) pack(f, path + "/", out, b);
        }
    }

    static void exportTo(File sd, Properties settings, File archive) throws IOException {
        if (!new File(sd, "edgetx.sdcard.version").isFile())
            throw new IOException("Missing EdgeTX SD marker");
        Budget b = new Budget();
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(archive)))) {
            zip.setLevel(1);
            pack(sd, "", zip, b);
            settings.setProperty("format", "GND-TX16S-1");
            settings.setProperty("entries", Integer.toString(b.entries));
            zip.putNextEntry(new ZipEntry(META));
            settings.store(zip, "GND Full");
            zip.closeEntry();
        }
    }

    static void receive(InputStream in, File archive) throws IOException {
        receive(in, archive, SILENT);
    }

    static void receive(InputStream in, File archive, Progress progress) throws IOException {
        byte[] bytes = new byte[65536];
        long count = 0;
        try (OutputStream out = new FileOutputStream(archive)) {
            int n;
            while ((n = in.read(bytes)) != -1) {
                if (n == 0) throw new IOException("No data returned by file provider");
                count += n;
                if (count > MAX) throw new IOException("Backup exceeds size limit");
                progress.update("Reading ZIP (KiB)", (int)(count / 1024), 0);
                out.write(bytes, 0, n);
            }
        }
    }

    private static Properties extract(File archive, File stage, Progress progress) throws IOException {
        Budget b = new Budget();
        Properties p = new Properties();
        Set<String> seen = new HashSet<>();
        try (ZipFile zip = new ZipFile(archive)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                progress.update("Checking ZIP", seen.size() + 1, zip.size());
                ZipEntry e = entries.nextElement();
                String name = e.getName();
                if (!seen.add(name)) throw new IOException("Duplicate ZIP entry");
                if (META.equals(name)) {
                    if (e.getSize() > 65536) throw new IOException("Invalid preferences");
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    try (InputStream in = zip.getInputStream(e)) { b.copy(in, out, e); }
                    p.load(new ByteArrayInputStream(out.toByteArray()));
                    continue;
                }
                b.entry();
                if (!name.startsWith(SD)) throw new IOException("Expected a GND configuration backup");
                String path = name.substring(SD.length(), name.length() - (e.isDirectory() ? 1 : 0));
                check(path);
                File target = new File(stage, path);
                if (!target.getCanonicalPath().startsWith(stage.getCanonicalPath() + File.separator))
                    throw new IOException("Unsafe ZIP entry");
                if (e.isDirectory()) {
                    Files.createDirectories(target.toPath());
                } else {
                    Files.createDirectories(target.getParentFile().toPath());
                    try (InputStream in = zip.getInputStream(e);
                         OutputStream out = Files.newOutputStream(target.toPath(),
                                 java.nio.file.StandardOpenOption.CREATE_NEW)) {
                        b.copy(in, out, e);
                    }
                }
            }
        }
        if (!"GND-TX16S-1".equals(p.getProperty("format"))
                || !Integer.toString(b.entries).equals(p.getProperty("entries"))
                || !new File(stage, "edgetx.sdcard.version").isFile())
            throw new IOException("Incomplete or incompatible backup");
        return p;
    }

    private static void move(File src, File dst) throws IOException {
        if (dst.exists() || !src.renameTo(dst)) throw new IOException("Cannot move " + src.getName());
    }

    // Preserve the SD root itself: it is mounted by the live WASM instance.
    static void restore(File sd, File archive, Apply validate, Apply apply) throws IOException {
        restore(sd, archive, validate, apply, SILENT);
    }

    // Compare the exact contents, including empty directories and extra files.
    private static final class Compare {
        final byte[] a = new byte[65536], b = new byte[65536];
        final Progress progress;
        int checked;
        Compare(Progress progress) { this.progress = progress; }

        boolean same(File source, File live, int total) throws IOException {
            progress.update("Comparing EdgeTX", ++checked, total);
            if (Files.isSymbolicLink(live.toPath())) return false;
            if (source.isDirectory()) {
                if (!live.isDirectory()) return false;
                File[] entries = children(source);
                if (entries.length != children(live).length) return false;
                for (File f : entries)
                    if (!same(f, new File(live, f.getName()), total)) return false;
                return true;
            }
            if (!live.isFile() || source.length() != live.length()) return false;
            try (InputStream x = new FileInputStream(source);
                 DataInputStream y = new DataInputStream(new FileInputStream(live))) {
                int n;
                while ((n = x.read(a)) != -1) {
                    y.readFully(b, 0, n);
                    for (int i = 0; i < n; i++) if (a[i] != b[i]) return false;
                }
                return y.read() == -1;
            }
        }
    }

    private static void stageCopy(File src, File dst, Progress progress) throws IOException {
        progress.update("Preparing " + src.getName(), 0, 0);
        if (src.isDirectory()) {
            if (!dst.mkdir()) throw new IOException("Cannot create EdgeTX staging folder");
            for (File child : children(src)) stageCopy(child, new File(dst, child.getName()), progress);
        } else {
            Files.copy(src.toPath(), dst.toPath());
        }
    }

    static void restore(File sd, File archive, Apply validate, Apply apply, Progress progress) throws IOException {
        // Inflate into the app cache. Avoid thousands of create/delete calls on shared storage.
        File unpacked = Files.createTempDirectory(archive.getParentFile().toPath(), "gnd-unpack-").toFile();
        try {
            Properties values = extract(archive, unpacked, progress);
            validate.run(values);
            install(sd, unpacked, values, apply, progress);
        } finally { remove(unpacked); }
    }

    private static void install(File sd, File unpacked, Properties values, Apply apply,
            Progress progress) throws IOException {
        File parent = sd.getParentFile();
        recover(sd); // one that failed earlier in this process
        File stage = Files.createTempDirectory(parent.toPath(), ".gnd-stage-").toFile();
        try {
            File version = new File(unpacked, "edgetx.sdcard.version");
            if (version.length() > 256 || !Arrays.equals(Files.readAllBytes(version.toPath()),
                    Files.readAllBytes(new File(sd, "edgetx.sdcard.version").toPath())))
                throw new IOException("EdgeTX SD versions differ");
            if (new File(sd, "RADIO/radio.yml").isFile() && new File(unpacked, "RADIO/radio.yml").length() == 0)
                throw new IOException("Missing EdgeTX radio settings");
            Compare comparison = new Compare(progress);
            Set<String> keep = new HashSet<>();
            int total = Integer.parseInt(values.getProperty("entries"));
            for (File child : children(unpacked)) {
                File live = new File(sd, child.getName());
                if (comparison.same(child, live, total)) keep.add(child.getName());
                else stageCopy(child, new File(stage, child.getName()), progress);
            }
            progress.update("Applying configuration", -1, 0);
            File old = Files.createTempDirectory(parent.toPath(), ".gnd-before-").toFile();
            writeJournal(sd, stage, old, false);
            try {
                for (File f : children(sd))
                    if (!keep.contains(f.getName())) move(f, new File(old, f.getName()));
                for (File f : children(stage)) move(f, new File(sd, f.getName()));
                apply.run(values);
                writeJournal(sd, stage, old, true);
            } catch (IOException | RuntimeException failure) {
                try {
                    recover(sd);
                } catch (IOException | RuntimeException rollback) {
                    throw new IOException("Recovery needed. Previous files at " + old, rollback);
                }
                throw failure;
            }
            progress.update("Finishing restore", -1, 0);
            recover(sd);
        } finally { if (!journal(sd).exists()) remove(stage); }
    }

    /**
     * Beside the SD folder while an import moves files. It names the staged and the previous files,
     * so a killed app can go back at the next start instead of running with half of each.
     */
    private static File journal(File sd) { return new File(sd.getParentFile(), ".gnd-restore"); }

    private static void writeJournal(File sd, File stage, File old, boolean done) throws IOException {
        Properties p = new Properties();
        p.setProperty("stage", stage.getName());
        p.setProperty("old", old.getName());
        p.setProperty("done", Boolean.toString(done));
        // The names being installed; one still in stage has not been installed yet.
        if (!done) p.setProperty("new", String.join("/", stage.list() == null ? new String[0] : stage.list()));
        storeJournal(sd, p);
    }

    /** Replaces the journal in one step: a kill leaves the previous one or this one. */
    private static void storeJournal(File sd, Properties p) throws IOException {
        File tmp = new File(sd.getParentFile(), ".gnd-restore.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            p.store(out, null);
            out.getFD().sync();
        }
        Files.move(tmp.toPath(), journal(sd).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Finishes an interrupted import: undone when it was still moving files, cleaned up when it was
     * complete. Call before EdgeTX opens the folder. Safe to repeat; nothing to do without a journal.
     */
    public static void recover(File sd) throws IOException { recover(sd, () -> {}); }

    /** {@code step} runs after each change on disk; tests stop there, as a kill would. */
    static void recover(File sd, Runnable step) throws IOException {
        File journal = journal(sd);
        if (!journal.isFile()) return;
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(journal)) { p.load(in); }
        File stage = sibling(sd, p.getProperty("stage"), ".gnd-stage-");
        File old = sibling(sd, p.getProperty("old"), ".gnd-before-");
        if (!"true".equals(p.getProperty("done"))) {
            for (String name : p.getProperty("new", "").split("/")) {
                // Gone from stage: installed. Not there before the import: goes again.
                if (!name.isEmpty() && !name.equals(".") && !name.equals("..") && !new File(stage, name).exists() && !new File(old, name).exists())
                    remove(new File(sd, name));
                step.run();
            }
            // Before the previous files go back: from here on, a name in neither stage nor old may
            // be a restored one, and a repeat must not take it for an installed one.
            p.remove("new");
            storeJournal(sd, p);
            step.run();
            if (old.isDirectory()) {
                for (File f : children(old)) {
                    File target = new File(sd, f.getName());
                    remove(target);
                    step.run();
                    move(f, target);
                    step.run();
                }
            }
        }
        remove(old);
        step.run();
        remove(stage);
        step.run();
        if (!journal.delete()) throw new IOException("Cannot finish configuration recovery");
    }

    private static File sibling(File sd, String name, String prefix) throws IOException {
        if (name == null || !name.startsWith(prefix) || name.contains("/"))
            throw new IOException("Damaged configuration recovery file");
        return new File(sd.getParentFile(), name);
    }

    static void remove(File file) {
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory()) {
            File[] list = file.listFiles();
            if (list != null) for (File child : list) remove(child);
        }
        file.delete();
    }
}
