package com.flyingcomputer.gndfull.edgetx;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class EdgeTxRadioPrefsTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void patchStickMode_replacesExistingValue() throws Exception {
        File radio = folder.newFile("radio.yml");
        try (FileOutputStream fos = new FileOutputStream(radio)) {
            fos.write("header: 1\nstickMode: 0\n".getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(EdgeTxRadioPrefs.patchStickMode(radio, EdgeTxRadioPrefs.STICK_MODE_2));
        String body = new String(java.nio.file.Files.readAllBytes(radio.toPath()), StandardCharsets.UTF_8);
        assertTrue(body.contains("stickMode: 1"));
        assertFalse(EdgeTxRadioPrefs.patchStickMode(radio, EdgeTxRadioPrefs.STICK_MODE_2));
    }

    @Test
    public void patchStickMode_appendsWhenMissing() throws Exception {
        File radio = folder.newFile("radio.yml");
        try (FileOutputStream fos = new FileOutputStream(radio)) {
            fos.write("header: 1\n".getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(EdgeTxRadioPrefs.patchStickMode(radio, EdgeTxRadioPrefs.STICK_MODE_2));
        String body = new String(java.nio.file.Files.readAllBytes(radio.toPath()), StandardCharsets.UTF_8);
        assertEquals("header: 1\nstickMode: 1\n", body);
    }

    @Test
    public void applyDefaults_doesNotRewriteExistingRadioYaml() throws Exception {
        File sd = folder.newFolder("sd");
        File radioDir = new File(sd, "RADIO");
        assertTrue(radioDir.mkdirs());
        File radio = new File(radioDir, "radio.yml");
        String original = "checksum: 12979\nstickMode: 0\n";
        try (FileOutputStream fos = new FileOutputStream(radio)) {
            fos.write(original.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(EdgeTxRadioPrefs.ApplyResult.READY, EdgeTxRadioPrefs.applyDefaults(sd));
        String body = new String(java.nio.file.Files.readAllBytes(radio.toPath()), StandardCharsets.UTF_8);
        assertEquals(original, body);
        assertEquals(EdgeTxRadioPrefs.ApplyResult.NOOP, EdgeTxRadioPrefs.applyDefaults(sd));
        assertEquals(
                original,
                new String(java.nio.file.Files.readAllBytes(radio.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void crc16_isTheOneEdgeTxUses() {
        assertEquals(0x29B1, EdgeTxRadioPrefs.crc16("123456789".getBytes(StandardCharsets.US_ASCII)));
    }

    /** EdgeTX drops the whole file, and falls back to Mode 1, when the checksum does not match. */
    @Test
    public void patchStickMode_updatesChecksumAndKeepsEveryOtherByte() throws Exception {
        String rest = "manuallyEdited: 0\r\nstickMode: 0\r\nownerRegistrationID: \"\u00e9\"\r\n";
        File radio = folder.newFile("radio.yml");
        java.nio.file.Files.write(
                radio.toPath(), ("checksum: 1\r\n" + rest).getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(EdgeTxRadioPrefs.patchStickMode(radio, EdgeTxRadioPrefs.STICK_MODE_2));

        String want = rest.replace("stickMode: 0", "stickMode: 1");
        int crc = EdgeTxRadioPrefs.crc16(want.getBytes(StandardCharsets.ISO_8859_1));
        assertEquals(
                "checksum: " + crc + "\r\n" + want,
                new String(java.nio.file.Files.readAllBytes(radio.toPath()), StandardCharsets.ISO_8859_1));
        assertFalse(new File(radio.getPath() + ".gnd").exists());
    }
}
