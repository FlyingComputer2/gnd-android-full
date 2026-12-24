package com.flyingcomputer.gndfull;

import java.io.*;
import java.nio.file.Files;
import java.util.Properties;
import java.util.zip.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ConfigZipTest {
    private static File file(File dir, String name, int value) throws IOException {
        File f = new File(dir, name);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), new byte[]{(byte)value});
        return f;
    }

    @Test public void completeTreeAndRollback() throws Exception {
        File parent = Files.createTempDirectory("gnd").toFile();
        try {
            File sd = new File(parent, "sd");
            File zip = new File(parent, "config.zip");
            file(sd, "edgetx.sdcard.version", 1);
            File radio = file(sd, "RADIO/radio.yml", 2);
            file(sd, "MODELS/model1.yml", 3);
            file(sd, "SCRIPTS/tools/test.lua", 4);
            file(sd, "SOUNDS/en/test.wav", 5);
            new File(sd, "empty").mkdir();
            Properties prefs = new Properties();
            prefs.setProperty("slots", "custom");
            ConfigZip.exportTo(sd, prefs, zip);
            file(sd, "RADIO/radio.yml", 7);
            File extra = file(sd, "extra", 8);
            assertThrows(IOException.class, () -> ConfigZip.restore(sd, zip, p -> {}, p -> {
                throw new IOException("preference write failed");
            }));
            assertTrue(extra.isFile());
            assertEquals(7, Files.readAllBytes(radio.toPath())[0]);
            ConfigZip.restore(sd, zip, p -> {}, p -> assertEquals("custom", p.getProperty("slots")));
            assertFalse(extra.exists());
            assertEquals(2, Files.readAllBytes(radio.toPath())[0]);
            assertTrue(new File(sd, "empty").isDirectory());
            assertTrue(new File(sd, "MODELS/model1.yml").isFile());
            assertTrue(new File(sd, "SCRIPTS/tools/test.lua").isFile());
            assertTrue(new File(sd, "SOUNDS/en/test.wav").isFile());
        } finally { ConfigZip.remove(parent); }
    }

    @Test public void rejectsUnsafeAndIncompleteBackupsBeforeReplacement() throws Exception {
        File parent = Files.createTempDirectory("bad").toFile();
        try {
            File sd = new File(parent, "sd");
            File original = file(sd, "MODELS/model.yml", 1);
            File zip = new File(parent, "test.zip");
            for (String name : new String[]{"edgetx/sd/../outside", "edgetx/sd/foo", "unknown"}) {
                try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
                    out.putNextEntry(new ZipEntry(name));
                    out.write(1);
                }
                assertThrows(IOException.class, () -> ConfigZip.restore(sd, zip, p -> {}, p -> {}));
                assertFalse(new File(parent, "outside").exists());
                assertTrue(original.exists());
            }
        } finally { ConfigZip.remove(parent); }
    }

    @Test public void cancelledImportAndUnchangedFolder() throws Exception {
        File parent = Files.createTempDirectory("restore").toFile();
        try {
            File sd = new File(parent, "sd");
            File zip = new File(parent, "config.zip");
            file(sd, "edgetx.sdcard.version", 1);
            File sound = file(sd, "SOUNDS/en/test.wav", 2);
            File model = file(sd, "MODELS/model1.yml", 3);
            ConfigZip.exportTo(sd, new Properties(), zip);
            file(sd, "MODELS/model1.yml", 7);
            assertThrows(InterruptedIOException.class, () ->
                    ConfigZip.restore(sd, zip, p -> {}, p -> fail("applied despite cancel"),
                            (phase, done, total) -> {
                                if (phase.equals("Applying configuration")) throw new InterruptedIOException();
                            }));
            assertEquals(7, Files.readAllBytes(model.toPath())[0]);
            ConfigZip.restore(sd, zip, p -> {}, p -> {}, (phase, done, total) -> {
                assertFalse(phase.equals("Preparing SOUNDS"));
            });
            assertEquals(3, Files.readAllBytes(model.toPath())[0]);
            assertTrue(sound.exists());
        } finally { ConfigZip.remove(parent); }
    }

    private static int value(File f) throws IOException { return Files.readAllBytes(f.toPath())[0]; }

    /** An Error skips the rollback, as a killed app does. Then also undo part of the moves by hand. */
    @Test public void killedImportGoesBackAtTheNextStart() throws Exception {
        for (int stop = 0; stop < 3; stop++) {
            File parent = Files.createTempDirectory("killed").toFile();
            try {
                File sd = new File(parent, "sd");
                File zip = new File(parent, "config.zip");
                file(sd, "edgetx.sdcard.version", 1);
                file(sd, "RADIO/radio.yml", 2);
                file(sd, "MODELS/model1.yml", 3);
                file(sd, "NEW/only-in-backup", 4);
                ConfigZip.exportTo(sd, new Properties(), zip);
                ConfigZip.remove(new File(sd, "NEW"));
                file(sd, "RADIO/radio.yml", 7);
                file(sd, "MODELS/model1.yml", 8);
                file(sd, "MINE/keep", 9);
                assertThrows(Error.class, () -> ConfigZip.restore(sd, zip, p -> {}, p -> {
                    throw new Error("killed");
                }));
                assertEquals(2, value(new File(sd, "RADIO/radio.yml")));
                File stage = parent.listFiles((d, n) -> n.startsWith(".gnd-stage-"))[0];
                File old = parent.listFiles((d, n) -> n.startsWith(".gnd-before-"))[0];
                if (stop > 0) { // killed before these were installed
                    assertTrue(new File(sd, "NEW").renameTo(new File(stage, "NEW")));
                    assertTrue(new File(sd, "RADIO").renameTo(new File(stage, "RADIO")));
                }
                if (stop > 1) { // killed before this one was moved away
                    assertTrue(new File(old, "RADIO").renameTo(new File(sd, "RADIO")));
                }
                for (int i = 0; i < 2; i++) { // the second time there is nothing to do
                    ConfigZip.recover(sd);
                    assertEquals(7, value(new File(sd, "RADIO/radio.yml")));
                    assertEquals(8, value(new File(sd, "MODELS/model1.yml")));
                    assertEquals(9, value(new File(sd, "MINE/keep")));
                    assertFalse(new File(sd, "NEW").exists());
                    assertEquals(0, parent.listFiles((d, n) -> n.startsWith(".gnd-")).length);
                }
            } finally { ConfigZip.remove(parent); }
        }
    }

    /** The recovery itself is killed after any of its steps; the next start still has the files. */
    @Test public void killedRecoveryCanBeRepeated() throws Exception {
        boolean finished = false;
        for (int stop = 1; !finished; stop++) {
            File parent = Files.createTempDirectory("rekilled").toFile();
            try {
                File sd = new File(parent, "sd");
                File zip = new File(parent, "config.zip");
                file(sd, "edgetx.sdcard.version", 1);
                file(sd, "RADIO/radio.yml", 2);
                file(sd, "MODELS/model1.yml", 3);
                file(sd, "NEW/only-in-backup", 4);
                ConfigZip.exportTo(sd, new Properties(), zip);
                ConfigZip.remove(new File(sd, "NEW"));
                file(sd, "RADIO/radio.yml", 7);
                file(sd, "MODELS/model1.yml", 8);
                assertThrows(Error.class, () -> ConfigZip.restore(sd, zip, p -> {}, p -> {
                    throw new Error("killed");
                }));
                int[] left = {stop};
                try {
                    ConfigZip.recover(sd, () -> { if (--left[0] == 0) throw new Error("killed again"); });
                    finished = true;
                } catch (Error killed) { assertEquals("killed again", killed.getMessage()); }
                ConfigZip.recover(sd);
                assertEquals("stop " + stop, 7, value(new File(sd, "RADIO/radio.yml")));
                assertEquals("stop " + stop, 8, value(new File(sd, "MODELS/model1.yml")));
                assertFalse(new File(sd, "NEW").exists());
                assertEquals(0, parent.listFiles((d, n) -> n.startsWith(".gnd-")).length);
            } finally { ConfigZip.remove(parent); }
        }
    }

    @Test public void finishedImportLeavesNothingBehind() throws Exception {
        File parent = Files.createTempDirectory("done").toFile();
        try {
            File sd = new File(parent, "sd");
            File zip = new File(parent, "config.zip");
            file(sd, "edgetx.sdcard.version", 1);
            File model = file(sd, "MODELS/model1.yml", 3);
            ConfigZip.exportTo(sd, new Properties(), zip);
            file(sd, "MODELS/model1.yml", 8);
            ConfigZip.restore(sd, zip, p -> {}, p -> {});
            assertEquals(3, value(model));
            assertEquals(0, parent.listFiles((d, n) -> n.startsWith(".gnd-")).length);
        } finally { ConfigZip.remove(parent); }
    }

    @Test public void ratiosAndPriority() {
        assertEquals(4f/3, DisplayFit.aspect(720, 576, 16, 15, 0), 0.001f);
        assertEquals(9f/16, DisplayFit.aspect(1920, 1080, 1, 1, 90), 0.001f);
        for (float ratio : new float[]{4f/3, 16f/9}) {
            DisplayFit video = new DisplayFit(400, 370, ratio, true, true);
            DisplayFit radio = new DisplayFit(400, 370, ratio, false, true);
            assertTrue(video.videoHeight > radio.videoHeight);
            assertTrue(video.lcdHeight < radio.lcdHeight);
            for (DisplayFit f : new DisplayFit[]{video, radio}) {
                assertTrue(f.videoHeight + f.lcdHeight <= 370);
                assertEquals(ratio, (float) f.videoWidth / f.videoHeight, 0.01f);
            }
        }
    }
}
