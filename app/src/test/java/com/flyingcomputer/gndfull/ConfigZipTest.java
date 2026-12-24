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
