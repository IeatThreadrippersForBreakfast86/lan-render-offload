package dev.lanrender.chunky;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure helpers for the Chunky auto pre-generation marker file and the cover
 * screen text. The marker lives in the world save folder:
 * <pre>
 * {
 *   "status": "pending",
 *   "radius": 500
 * }
 * </pre>
 * A new world gets a pending marker before Chunky starts. A finished task
 * changes it to done. If the player leaves during generation, the pending
 * marker resumes the task on the next entry.
 */
public final class ChunkyAutoState {
    public static final String MARKER_FILE = ".lanrender-chunky.json";

    public enum Status {
        NONE,
        PENDING,
        DONE
    }

    public record Marker(Status status, int radius) {
    }

    private static final Pattern STATUS_PATTERN = Pattern.compile("\"status\"\\s*:\\s*\"(pending|done)\"");
    private static final Pattern RADIUS_PATTERN = Pattern.compile("\"radius\"\\s*:\\s*(\\d{1,6})");

    private ChunkyAutoState() {
    }

    public static Marker read(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return new Marker(Status.NONE, 0);
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            Matcher statusMatcher = STATUS_PATTERN.matcher(text);
            if (!statusMatcher.find()) {
                return new Marker(Status.NONE, 0);
            }
            Status status = "pending".equals(statusMatcher.group(1)) ? Status.PENDING : Status.DONE;
            int radius = 0;
            Matcher radiusMatcher = RADIUS_PATTERN.matcher(text);
            if (radiusMatcher.find()) {
                try {
                    radius = Integer.parseInt(radiusMatcher.group(1));
                } catch (NumberFormatException ignored) {
                    radius = 0;
                }
            }
            return new Marker(status, radius);
        } catch (IOException | RuntimeException e) {
            return new Marker(Status.NONE, 0);
        }
    }

    public static boolean write(Path file, Status status, int radius) {
        if (file == null || status == Status.NONE) {
            return false;
        }
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            String value = status == Status.PENDING ? "pending" : "done";
            String json = String.format(Locale.ROOT,
                    "{\n  \"status\": \"%s\",\n  \"radius\": %d\n}\n", value, radius);
            Files.writeString(file, json, StandardCharsets.UTF_8);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    public static void delete(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException | RuntimeException ignored) {
        }
    }

    /** Formats a remaining time in seconds for the cover screen. */
    public static String formatEta(long seconds) {
        if (seconds < 0L) {
            return "Estimating...";
        }
        if (seconds < 10L) {
            return "A few seconds";
        }
        if (seconds < 60L) {
            return seconds + " s";
        }
        long minutes = seconds / 60L;
        long restSeconds = seconds % 60L;
        if (minutes < 60L) {
            return String.format(Locale.ROOT, "%d min %02d s", minutes, restSeconds);
        }
        long hours = minutes / 60L;
        long restMinutes = minutes % 60L;
        return String.format(Locale.ROOT, "%d h %02d min", hours, restMinutes);
    }

    /** Formats a progress fraction (0 to 1) as a whole percent. */
    public static String formatPercent(float progress, boolean complete) {
        if (complete) {
            return "100%";
        }
        float clamped = Math.max(0f, Math.min(1f, progress));
        int percent = (int) Math.floor(clamped * 100f);
        if (percent > 99) {
            percent = 99;
        }
        return percent + "%";
    }

    public static String formatNumber(long value) {
        return String.format(Locale.ROOT, "%,d", Math.max(0L, value));
    }

    public static String formatRate(double rate) {
        if (!(rate > 0d) || Double.isNaN(rate) || Double.isInfinite(rate)) {
            return "0.0";
        }
        return String.format(Locale.ROOT, "%.1f", rate);
    }

    /** Estimates the total chunk count from the current count and fraction. */
    public static long estimateTotalChunks(long chunks, float progress) {
        if (chunks <= 0L || progress <= 0.01f || progress > 1f) {
            return -1L;
        }
        return Math.round((double) chunks / (double) progress);
    }
}
