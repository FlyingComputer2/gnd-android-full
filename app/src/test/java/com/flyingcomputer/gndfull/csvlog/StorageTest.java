package com.flyingcomputer.gndfull.csvlog;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

public class StorageTest {
    @Test public void pauseAndResumeKeepHeadersAndHistory() throws Exception {
        Path app = Files.createTempDirectory("app");
        Path card = Files.createTempDirectory("card");
        CsvLogService s = new CsvLogService(app.toFile(), "20261224-160000", 1, 10000);
        s.onDatagram("rov.link.1 H value".getBytes());
        s.onDatagram("rov.link.1 D 1".getBytes());
        s.useStorage(card.toFile());
        s.onDatagram("rov.link.1 D 2".getBytes());
        s.useStorage(Files.createTempFile("blocked", ".tmp").resolve("logs").toFile());
        s.onDatagram("rov.link.1 D 3".getBytes());
        assertNull(s.directory());
        s.phoneRow("sys", "time", false, "123");
        s.useStorage(card.toFile());
        s.onDatagram("rov.link.1 D 4".getBytes());
        assertEquals(3, s.exportZip(ByteArrayOutputStream::new));
        s.close();
    }

    @Test public void privateLogsOnlyUsedForExportAndExplicitCleanup() throws Exception {
        Path app = Files.createTempDirectory("legacy");
        Path logs = Files.createDirectories(app.resolve("linklog/20261224-120000"));
        Path old = Files.createFile(logs.resolve("rov_link.1.log.000"));
        Files.write(old, new byte[]{1});
        Path settings = Files.createFile(app.resolve("radio.yml"));
        Path other = Files.createFile(logs.resolve("notes.txt"));
        Path shared = Files.createTempDirectory("shared");
        CsvLogService s = new CsvLogService(null, "20261224-160000", 1, 10000);
        java.io.File legacy = app.resolve("linklog").toFile();
        s.useStorage(null, legacy);
        s.phoneRow("sys", "time", false, "123");
        s.maintain(60000);
        assertEquals(0, s.stats().rows);
        assertTrue(Files.exists(old));
        s.useStorage(shared.toFile());
        s.phoneRow("sys", "time", false, "124");
        assertEquals(2, s.exportZip(ByteArrayOutputStream::new));
        assertEquals(1, s.deleteLegacyLogs(java.util.Collections.singletonList(legacy)));
        assertFalse(Files.exists(old));
        assertTrue(Files.exists(settings));
        assertTrue(Files.exists(other));
        assertEquals(1, s.exportZip(ByteArrayOutputStream::new));
        s.close();
    }
}
