package com.flyingcomputer.gndfull.csvlog;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Read only the original length of each append-only log, even during recording. */
final class MetricsArchive {
    private final List<Part> parts = new ArrayList<>();

    private static final class Part {
        final File file;
        final long length;

        Part(File file) {
            this.file = file;
            length = file.length();
        }
    }

    private static File[] children(File dir) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("Cannot read metrics folder");
        return files;
    }

    MetricsArchive(Iterable<File> roots, Object writerLock) throws IOException {
        for (File root : roots) addRoot(root, writerLock);
    }

    private void addRoot(File root, Object writerLock) throws IOException {
        if (Files.isSymbolicLink(root.toPath()) || !root.exists()) return;
        for (File session : children(root)) {
            if (!session.getName().matches("[0-9]{8}-[0-9]{6}")
                    || !session.isDirectory() || Files.isSymbolicLink(session.toPath())) continue;
            for (File file : children(session)) {
                String name = file.getName();
                if (!name.matches("[^/\\\\]+\\.log\\.[0-9]+") || !file.isFile()
                        || Files.isSymbolicLink(file.toPath())) continue;
                // Capture length between row writes. Never hold this lock during compression.
                synchronized (writerLock) {
                    Part part = new Part(file);
                    if (part.length > 0) parts.add(part);
                }
            }
        }
    }

    int deleteLogs() throws IOException {
        int count = 0;
        for (Part part : parts) {
            if (!part.file.delete()) throw new IOException("Deleted " + count + " logs, then deletion failed");
            count++;
        }
        return count;
    }

    int write(CsvLogService.Destination destination) throws IOException {
        if (parts.isEmpty()) throw new IOException("No recorded metrics yet");
        byte[] buffer = new byte[65536];
        OutputStream out = destination.open();
        if (out == null) throw new IOException("Cannot open destination");
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(out, buffer.length))) {
            zip.setLevel(1);
            java.util.Set<String> names = new java.util.HashSet<>();
            for (Part part : parts) {
                File file = part.file;
                String path = file.getParentFile().getName() + "/" + file.getName();
                String unique = path;
                for (int i = 2; !names.add(unique); i++) unique = "storage-" + i + "/" + path;
                ZipEntry entry = new ZipEntry(unique);
                entry.setTime(file.lastModified());
                zip.putNextEntry(entry);
                try (FileInputStream input = new FileInputStream(file)) {
                    long left = part.length;
                    while (left > 0) {
                        int n = input.read(buffer, 0, (int) Math.min(left, buffer.length));
                        if (n < 0) throw new IOException("Log shortened during export");
                        zip.write(buffer, 0, n);
                        left -= n;
                    }
                }
                zip.closeEntry();
            }
        }
        return parts.size();
    }
}
