package com.flyingcomputer.gndfull.csvlog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class CsvLogServiceTest {
    private Path tmp;

    @Before
    public void setUp() throws IOException {
        tmp = Files.createTempDirectory("csvlogsvc");
    }

    @After
    public void tearDown() {
        deleteTree(tmp.toFile());
    }

    private static void deleteTree(File f) {
        final File[] list = f.listFiles();
        if (list != null) {
            for (File c : list) {
                deleteTree(c);
            }
        }
        f.delete();
    }

    private String read(String session, String name) throws IOException {
        return new String(Files.readAllBytes(new File(new File(tmp.toFile(), session), name).toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void boardsAndPhoneStreamsGoToTheSessionDirectory() throws IOException {
        final CsvLogService s = new CsvLogService(tmp.toFile(), "20261222-070000", 4, 1L << 30);
        s.onDatagram("gnd.sys_stat.12 H boot_us,heap".getBytes(StandardCharsets.UTF_8));
        s.onDatagram("gnd.sys_stat.12 D 100,5".getBytes(StandardCharsets.UTF_8));
        s.phoneRow("sys_stat", "boot_us,battery_pct", false, "7,81");
        s.close();
        assertEquals("boot_us,heap\n100,5\n", read("20261222-070000", "gnd_sys_stat.12.log.000"));
        assertEquals("boot_us,battery_pct\n7,81\n", read("20261222-070000", "phone_sys_stat.4.log.000"));
    }

    @Test
    public void disabledWritesNothing() {
        final CsvLogService s = new CsvLogService(tmp.toFile(), "s", 1, 1L << 30);
        s.setEnabled(false);
        s.onDatagram("rov.x.1 H boot_us,a".getBytes(StandardCharsets.UTF_8));
        s.onDatagram("rov.x.1 D 1,1".getBytes(StandardCharsets.UTF_8));
        s.close();
        assertTrue(!new File(tmp.toFile(), "s").exists());
        assertEquals(0, s.stats().rows);
    }

    @Test
    public void maintainTrimsOldFilesToTheCap() throws IOException {
        final File old = new File(new File(tmp.toFile(), "old-session"), "rov_a.1.log.000");
        assertTrue(old.getParentFile().mkdirs());
        Files.write(old.toPath(), new byte[1000]);
        assertTrue(old.setLastModified(1000));
        final CsvLogService s = new CsvLogService(tmp.toFile(), "now", 2, 100);
        s.onDatagram("rov.x.1 H boot_us,a".getBytes(StandardCharsets.UTF_8));
        s.onDatagram("rov.x.1 D 1,1".getBytes(StandardCharsets.UTF_8));
        s.maintain(100_000);
        s.close();
        assertTrue(!old.exists());  // trimmed
        assertTrue(new File(new File(tmp.toFile(), "now"), "rov_x.1.log.000").exists());  // the open file stays
    }
}
