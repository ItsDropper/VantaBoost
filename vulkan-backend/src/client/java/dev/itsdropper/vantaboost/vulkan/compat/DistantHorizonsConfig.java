package dev.itsdropper.vantaboost.vulkan.compat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Selects Distant Horizons' Minecraft 1.21.11 Blaze3D rendering API before DH
 * loads its configuration. The previous setting is saved separately and
 * restored when the integration is no longer active.
 */
public final class DistantHorizonsConfig {
    private static final String SECTION = "[client.advanced.graphics.experimental]";
    private static final String KEY = "renderingApi";
    private static final String BLAZE_3D = "\"BLAZE_3D\"";
    private static final String MISSING = "<missing>";

    private DistantHorizonsConfig() {
    }

    /**
     * Enables DH's supported Blaze3D API path for Minecraft 1.21.11.
     *
     * @return true when the file now contains the required setting
     */
    public static synchronized boolean enableBlaze3dApi(Path configFile) throws IOException {
        Path backupFile = backupPath(configFile);
        List<String> lines = readLines(configFile);
        Location location = locate(lines);
        String current = location == null || location.keyLine < 0
                ? MISSING : valueAt(lines.get(location.keyLine));

        if (BLAZE_3D.equals(current)) {
            return true;
        }
        if (!MISSING.equals(current) && !isSupportedValue(current)) {
            throw new IOException("Unexpected Distant Horizons renderingApi value: " + current);
        }

        // Capture the value that currently belongs to the user. If it is not
        // our BLAZE_3D override, it may have been edited between launches and
        // must replace any older backup. When our override is still present,
        // preserve the original value we saved on the first eligible launch.
        writeAtomic(backupFile, current + System.lineSeparator());

        if (location == null || location.keyLine < 0) {
            insertSetting(lines);
        } else {
            lines.set(location.keyLine, replaceValue(lines.get(location.keyLine), BLAZE_3D));
        }
        writeLinesAtomic(configFile, lines);
        return true;
    }

    /**
     * Restores the user's original setting, but only if the current value is
     * still the value VantaBoost wrote. A manual edit made since then wins.
     */
    public static synchronized void restore(Path configFile) throws IOException {
        Path backupFile = backupPath(configFile);
        if (!Files.isRegularFile(backupFile)) {
            return;
        }

        String previous = Files.readString(backupFile, StandardCharsets.UTF_8).trim();
        if (!MISSING.equals(previous) && !isSupportedValue(previous)) {
            throw new IOException("Invalid VantaBoost Distant Horizons config backup");
        }

        if (Files.isRegularFile(configFile)) {
            List<String> lines = readLines(configFile);
            Location location = locate(lines);
            String current = location == null || location.keyLine < 0
                    ? MISSING : valueAt(lines.get(location.keyLine));
            if (BLAZE_3D.equals(current) && location != null && location.keyLine >= 0) {
                if (MISSING.equals(previous)) {
                    lines.remove(location.keyLine);
                } else {
                    lines.set(location.keyLine, replaceValue(lines.get(location.keyLine), previous));
                }
                writeLinesAtomic(configFile, lines);
            }
        }

        Files.deleteIfExists(backupFile);
    }

    /** Returns the current setting from the target TOML section, or null. */
    public static String readRenderingApi(Path configFile) throws IOException {
        if (!Files.isRegularFile(configFile)) {
            return null;
        }
        List<String> lines = readLines(configFile);
        Location location = locate(lines);
        if (location == null || location.keyLine < 0) {
            return null;
        }
        return valueAt(lines.get(location.keyLine));
    }

    private static Path backupPath(Path configFile) {
        return configFile.resolveSibling(configFile.getFileName() + ".vantaboost-rendering-api.bak");
    }

    private static List<String> readLines(Path file) throws IOException {
        return Files.isRegularFile(file)
                ? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8))
                : new ArrayList<>();
    }

    private static Location locate(List<String> lines) throws IOException {
        int sectionStart = -1;
        int sectionEnd = lines.size();
        int keyLine = -1;
        boolean inTarget = false;

        for (int i = 0; i < lines.size(); i++) {
            String trimmed = lines.get(i).trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                if (inTarget) {
                    sectionEnd = i;
                    inTarget = false;
                }
                if (trimmed.equals(SECTION)) {
                    if (sectionStart >= 0) {
                        throw new IOException("Duplicate Distant Horizons experimental config section");
                    }
                    sectionStart = i;
                    inTarget = true;
                }
                continue;
            }

            if (!inTarget || trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int equals = lines.get(i).indexOf('=');
            if (equals < 0 || !lines.get(i).substring(0, equals).trim().equals(KEY)) {
                continue;
            }
            if (keyLine >= 0) {
                throw new IOException("Duplicate Distant Horizons renderingApi setting");
            }
            keyLine = i;
        }

        return sectionStart < 0 ? null : new Location(sectionStart, sectionEnd, keyLine);
    }

    private static void insertSetting(List<String> lines) throws IOException {
        Location location = locate(lines);
        if (location == null) {
            if (!lines.isEmpty() && !lines.get(lines.size() - 1).isBlank()) {
                lines.add("");
            }
            lines.add(SECTION);
            lines.add(KEY + " = " + BLAZE_3D);
        } else {
            lines.add(location.sectionEnd, KEY + " = " + BLAZE_3D);
        }
    }

    private static String valueAt(String line) throws IOException {
        int equals = line.indexOf('=');
        if (equals < 0) {
            throw new IOException("Malformed Distant Horizons renderingApi setting");
        }
        int comment = commentIndex(line, equals + 1);
        String value = line.substring(equals + 1, comment < 0 ? line.length() : comment).trim();
        if (value.isEmpty()) {
            throw new IOException("Empty Distant Horizons renderingApi setting");
        }
        return value;
    }

    private static String replaceValue(String line, String replacement) throws IOException {
        int equals = line.indexOf('=');
        if (equals < 0) {
            throw new IOException("Malformed Distant Horizons renderingApi setting");
        }
        int start = equals + 1;
        while (start < line.length() && Character.isWhitespace(line.charAt(start))) {
            start++;
        }
        int comment = commentIndex(line, start);
        int end = comment < 0 ? line.length() : comment;
        while (end > start && Character.isWhitespace(line.charAt(end - 1))) {
            end--;
        }
        return line.substring(0, start) + replacement + line.substring(end);
    }

    private static int commentIndex(String line, int start) {
        boolean quoted = false;
        boolean escaped = false;
        for (int i = start; i < line.length(); i++) {
            char current = line.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (current == '\\' && quoted) {
                escaped = true;
            } else if (current == '"') {
                quoted = !quoted;
            } else if (current == '#' && !quoted) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isSupportedValue(String value) {
        return "\"AUTO\"".equals(value) || "\"OPEN_GL\"".equals(value) || BLAZE_3D.equals(value);
    }

    private static void writeLinesAtomic(Path path, List<String> lines) throws IOException {
        writeAtomic(path, String.join(System.lineSeparator(), lines) + System.lineSeparator());
    }

    private static void writeAtomic(Path path, String content) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, path.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private record Location(int sectionStart, int sectionEnd, int keyLine) {
    }
}
