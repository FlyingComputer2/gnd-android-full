package com.flyingcomputer.gndfull.edgetx;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Applies gnd-android-full defaults to EdgeTX {@code RADIO/radio.yml} on the SD seed root. */
public final class EdgeTxRadioPrefs {
    private static final String PREFS_MARKER = "edgetx.prefs.version";
    /** Bump to re-apply defaults on existing installs. */
    static final String PREFS_VERSION = "2";

    /** EdgeTX UI "Mode 2" is {@code stickMode: 1}. */
    public static final int STICK_MODE_2 = 1;

    private static final Pattern STICK_MODE_LINE =
            Pattern.compile("^(stickMode:[ \\t]*)(\\d+)", Pattern.MULTILINE);

    private static final Pattern CHECKSUM_LINE = Pattern.compile("checksum: \\d+([\\r\\n]+)");

    private EdgeTxRadioPrefs() {}

  public enum ApplyResult {
        NOOP,
        /** {@code radio.yml} already patched before wasm loaded settings. */
        READY,
        /** Wait for first boot to create {@code radio.yml}, then patch and restart radio once. */
        NEEDS_POST_BOOT_PATCH,
    }

    /**
     * Existing {@code radio.yml} is user data and must not be rewritten (checksum).
     * Stick mode is applied only after EdgeTX creates a new file on first boot.
     */
    public static ApplyResult applyDefaults(File sdRoot) throws IOException {
        if (sdRoot == null || !sdRoot.isDirectory()) {
            throw new IOException("invalid sd root");
        }
        File marker = new File(sdRoot, PREFS_MARKER);
        if (isPrefsApplied(marker)) {
            return ApplyResult.NOOP;
        }
        File radio = radioYaml(sdRoot);
        if (!radio.isFile()) {
            return ApplyResult.NEEDS_POST_BOOT_PATCH;
        }
        writeMarker(marker);
        return ApplyResult.READY;
    }

    /** True when first boot left a {@code radio.yml} that still needs {@link #completePostBootDefaults}. */
    public static boolean needsPostBootDefaults(File sdRoot) throws IOException {
        return !isPrefsApplied(new File(sdRoot, PREFS_MARKER)) && radioYaml(sdRoot).isFile();
    }

    /** With the radio stopped (it saves {@code radio.yml} on stop): patch stick mode and mark prefs applied. */
    public static boolean completePostBootDefaults(File sdRoot) throws IOException {
        File marker = new File(sdRoot, PREFS_MARKER);
        if (isPrefsApplied(marker)) {
            return false;
        }
        File radio = radioYaml(sdRoot);
        if (!radio.isFile()) {
            return false;
        }
        boolean patched = patchStickMode(radio, STICK_MODE_2);
        writeMarker(marker);
        return patched;
    }

    static boolean patchStickMode(File radioYaml, int stickMode) throws IOException {
        // ISO-8859-1 maps bytes 1:1, so everything not edited here stays byte-identical.
        String body = new String(Files.readAllBytes(radioYaml.toPath()), StandardCharsets.ISO_8859_1);
        Matcher matcher = STICK_MODE_LINE.matcher(body);
        String next;
        if (matcher.find()) {
            if (Integer.parseInt(matcher.group(2)) == stickMode) {
                return false;
            }
            next = body.substring(0, matcher.start(2)) + stickMode + body.substring(matcher.end(2));
        } else {
            String eol = body.contains("\r\n") ? "\r\n" : "\n";
            String suffix = body.endsWith("\n") || body.isEmpty() ? "" : eol;
            next = body + suffix + "stickMode: " + stickMode + eol;
        }
        // A file cut short by a kill would lose the settings: write beside it, then replace.
        File tmp = new File(radioYaml.getPath() + ".gnd");
        Files.write(tmp.toPath(), withChecksum(next).getBytes(StandardCharsets.ISO_8859_1));
        Files.move(tmp.toPath(), radioYaml.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return true;
    }

    /**
     * EdgeTX rejects a {@code radio.yml} whose leading {@code checksum:} line does not match the
     * rest and falls back to defaults: CRC-16/CCITT, initial 0xFFFF, over every byte after that
     * line's end of line (readYamlFile in EdgeTX's sdcard_yaml.cpp).
     */
    static String withChecksum(String body) {
        Matcher m = CHECKSUM_LINE.matcher(body);
        if (!m.lookingAt()) {
            return body;
        }
        String rest = body.substring(m.end());
        return "checksum: " + crc16(rest.getBytes(StandardCharsets.ISO_8859_1)) + m.group(1) + rest;
    }

    static int crc16(byte[] data) {
        int crc = 0xFFFF;
        for (byte b : data) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) {
                crc = ((crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1) & 0xFFFF;
            }
        }
        return crc;
    }

    private static File radioYaml(File sdRoot) {
        return new File(sdRoot, "RADIO/radio.yml");
    }

    private static boolean isPrefsApplied(File marker) throws IOException {
        if (!marker.isFile()) {
            return false;
        }
        try (BufferedReader reader =
                new BufferedReader(
                        new InputStreamReader(new FileInputStream(marker), StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            return line != null && PREFS_VERSION.equals(line.trim());
        }
    }

    private static void writeMarker(File marker) throws IOException {
        File parent = marker.getParentFile();
        if (parent != null && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("cannot create " + parent);
        }
        try (BufferedWriter writer =
                new BufferedWriter(
                        new OutputStreamWriter(new FileOutputStream(marker), StandardCharsets.UTF_8))) {
            writer.write(PREFS_VERSION);
            writer.newLine();
        }
    }
}
