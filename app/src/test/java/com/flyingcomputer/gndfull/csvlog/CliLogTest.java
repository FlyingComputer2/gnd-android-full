package com.flyingcomputer.gndfull.csvlog;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.Test;

public class CliLogTest {
    private static final String SESSION = "20261225-070007";

    private static String read(Path root) throws Exception {
        return new String(Files.readAllBytes(root.resolve(SESSION + "/phone_cli.23.log.000")),
                StandardCharsets.UTF_8);
    }

    @Test
    public void transcriptIsInTheMetricsZip() throws Exception {
        Path root = Files.createTempDirectory("cli");
        CsvLogService service = new CsvLogService(root.toFile(), SESSION, 23, 1 << 20);
        long[] now = {100};
        CliLog cli = new CliLog(service, Runnable::run, () -> now[0]++);
        cli.record("rov_l3", CliLog.COMMAND, "radio_info");
        cli.record("rov_l3", CliLog.REPLY, "channel=36, rate=\"MCS3\"\r\nrssi=-60\n");
        cli.record("rov_vs", CliLog.APP, "… no reply (2 s)");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertEquals(1, service.exportZip(() -> bytes));
        service.close();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            ZipEntry e = zip.getNextEntry();
            assertEquals(SESSION + "/phone_cli.23.log.000", e.getName());
            assertEquals("boot_us,console,kind,text\n"
                            + "100,rov_l3,cmd,\"radio_info\"\n"
                            + "101,rov_l3,reply,\"channel=36, rate=\"\"MCS3\"\"\"\n"
                            + "101,rov_l3,reply,\"rssi=-60\"\n"
                            + "102,rov_vs,app,\"… no reply (2 s)\"\n",
                    new String(zip.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    public void nothingIsWrittenOnTheCallersThread() throws Exception {
        Path root = Files.createTempDirectory("cli");
        CsvLogService service = new CsvLogService(root.toFile(), SESSION, 23, 1 << 20);
        ArrayDeque<Runnable> queue = new ArrayDeque<>();
        long[] now = {7};
        CliLog cli = new CliLog(service, queue::add, () -> now[0]);
        cli.record("gnd_l3", CliLog.COMMAND, "ping");
        assertFalse(Files.exists(root.resolve(SESSION)));
        now[0] = 9; // the row keeps the time it was recorded
        queue.remove().run();
        service.close();
        assertEquals("boot_us,console,kind,text\n7,gnd_l3,cmd,\"ping\"\n", read(root));
    }

    @Test
    public void respectsTheLoggingSwitchAndNeverThrows() throws Exception {
        Path root = Files.createTempDirectory("cli");
        CsvLogService service = new CsvLogService(root.toFile(), SESSION, 23, 1 << 20);
        service.setEnabled(false);
        new CliLog(service, Runnable::run, () -> 1).record("rov_rc", CliLog.COMMAND, "save");
        new CliLog(service, r -> { throw new RejectedExecutionException(); }, () -> 1)
                .record("rov_rc", CliLog.COMMAND, "save");
        service.close();
        assertFalse(Files.exists(root.resolve(SESSION)));
    }

    @Test
    public void controlCharactersCannotSplitARow() {
        assertEquals("\"a b c\"", CliLog.quote("a\rb\u0000c"));
        assertEquals("\"\"", CliLog.quote(""));
    }
}
