package com.flyingcomputer.gndfull.csvlog;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.Test;

public class MetricsArchiveTest {
    @Test
    public void exportsSessionsWhileRecording() throws Exception {
        Path root = Files.createTempDirectory("metrics");
        String current = "20261224-120000";
        CsvLogService service = new CsvLogService(root.toFile(), current, 1, 1);
        Path old = Files.createDirectory(root.resolve("20261223-080000"));
        Files.write(old.resolve("rov_link.2.log.000"), "rov".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Files.write(old.resolve("gnd_sys.1.log.001"), "gnd".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Files.write(old.resolve("notes.txt"), "excluded".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        service.phoneRow("sys", "time", false, "1");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int count = service.exportZip(() -> {
            service.phoneRow("sys", "time", false, "2");
            service.maintain(100000);
            return bytes;
        });
        service.close();
        assertEquals(3, count);
        Map<String, String> entries = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                entries.put(e.getName(), new String(zip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        assertEquals("rov", entries.get("20261223-080000/rov_link.2.log.000"));
        assertEquals("gnd", entries.get("20261223-080000/gnd_sys.1.log.001"));
        String phone = current + "/phone_sys.1.log.000";
        assertEquals("time\n1\n", entries.get(phone));
        assertEquals("time\n1\n2\n", new String(Files.readAllBytes(root.resolve(phone)), java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    public void canRetryAfterMissingLogsAndDestinationFailure() throws Exception {
        Path root = Files.createTempDirectory("empty");
        CsvLogService service = new CsvLogService(root.toFile(), "20261224-130000", 1, 10000);
        assertThrows(IOException.class, () -> service.exportZip(() -> {
            throw new AssertionError("Opened destination without logs");
        }));
        service.phoneRow("sys", "time", false, "1");
        assertThrows(IOException.class, () -> service.exportZip(() -> null));
        assertEquals(1, service.exportZip(ByteArrayOutputStream::new));
        service.close();
    }
}
