package com.flyingcomputer.gndfull.csvlog;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

public class StorageTest {
    @Test public void switchAndFailOverKeepHeadersAndHistory() throws Exception {
        Path app = Files.createTempDirectory("app");
        Path card = Files.createTempDirectory("card");
        CsvLogService s = new CsvLogService(app.toFile(), "20261224-160000", 1, 10000);
        s.onDatagram("rov.link.1 H value".getBytes());
        s.onDatagram("rov.link.1 D 1".getBytes());
        s.useStorage(card.toFile());
        s.onDatagram("rov.link.1 D 2".getBytes());
        s.useStorage(Files.createTempFile("blocked", ".tmp").resolve("logs").toFile());
        s.onDatagram("rov.link.1 D 3".getBytes());
        assertEquals(app.toFile(), s.directory());
        s.onDatagram("rov.link.1 D 4".getBytes());
        assertEquals(3, s.exportZip(ByteArrayOutputStream::new));
        s.close();
    }
}
