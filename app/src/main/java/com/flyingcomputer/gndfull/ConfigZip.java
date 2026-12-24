package com.flyingcomputer.gndfull;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

/** Portable GND preferences and the complete active simulator SD tree. */
final class ConfigZip {
    private static final String META = "gnd.properties", SD = "edgetx/sd/";
    private static final long MAX = 2L << 30;
    private static final int COUNT = 50000;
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
        try (OutputStream out = new FileOutputStream(archive)) { new Budget().copy(in, out, null); }
    }

    private static Properties extract(File archive, File stage) throws IOException {
        Budget b = new Budget();
        Properties p = new Properties();
        Set<String> seen = new HashSet<>();
        try (ZipFile zip = new ZipFile(archive)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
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
        File parent = sd.getParentFile();
        File stage = Files.createTempDirectory(parent.toPath(), ".gnd-stage-").toFile();
        try {
            Properties values = extract(archive, stage);
            validate.run(values);
            File version = new File(stage, "edgetx.sdcard.version");
            if (version.length() > 256 || !Arrays.equals(Files.readAllBytes(version.toPath()),
                    Files.readAllBytes(new File(sd, "edgetx.sdcard.version").toPath())))
                throw new IOException("EdgeTX SD versions differ");
            if (new File(sd, "RADIO/radio.yml").isFile() && new File(stage, "RADIO/radio.yml").length() == 0)
                throw new IOException("Missing EdgeTX radio settings");
            File old = Files.createTempDirectory(parent.toPath(), ".gnd-before-").toFile();
            List<File> installed = new ArrayList<>();
            try {
                for (File f : children(sd)) move(f, new File(old, f.getName()));
                for (File f : children(stage)) {
                    File target = new File(sd, f.getName());
                    move(f, target);
                    installed.add(target);
                }
                apply.run(values);
            } catch (IOException | RuntimeException failure) {
                try {
                    for (File f : installed) move(f, new File(stage, f.getName()));
                    for (File f : children(old)) move(f, new File(sd, f.getName()));
                } catch (IOException | RuntimeException rollback) {
                    throw new IOException("Recovery needed. Previous files at " + old, rollback);
                }
                throw failure;
            }
            remove(old);
        } finally { remove(stage); }
    }

    static void remove(File file) {
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory()) {
            File[] list = file.listFiles();
            if (list != null) for (File child : list) remove(child);
        }
        file.delete();
    }
}
