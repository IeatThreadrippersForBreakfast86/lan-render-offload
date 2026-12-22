package dev.lanrender.client;

import dev.lanrender.LanRenderConfig;
import dev.lanrender.LanRenderMod;
import net.minecraft.client.Minecraft;

/**
 * LanRender custom local engine controls frame work so the A8-6410 stays
 * responsive without lowering video quality.
 *
 * <p>It does three things:</p>
 * <ul>
 *   <li>Skips world rendering while the window is not focused, so an idle
 *   alt-tabbed game does not burn CPU or shared GPU memory bandwidth.</li>
 *   <li>Tracks a moving average frame time at the level render step.</li>
 *   <li>Limits how many compact terrain bytes are copied to GPU pages in one
 *   frame. A chunk that waits keeps its normal Minecraft VBO and draws with
 *   the stock path for that frame, so the picture is unchanged. When frames
 *   get slow, the budget shrinks to avoid upload spikes.</li>
 * </ul>
 */
public final class PerformanceEngine {
    private static final int MIN_UPLOAD_BUDGET_BYTES = 128 * 1024;
    private static final long SLOW_FRAME_NS = 22_000_000L;
    private static final long VERY_SLOW_FRAME_NS = 33_000_000L;
    private static final long LOG_INTERVAL_MS = 60_000L;

    private static volatile boolean backgroundThrottle = true;
    private static volatile boolean adaptiveUploadBudget = true;
    private static volatile int maxUploadBytesPerFrame = 2 * 1024 * 1024;

    private static long averageFrameNanos = 16_666_667L;
    private static long frameStartNanos;
    private static boolean frameActive;
    private static int uploadBytesThisFrame;
    private static int uploadsThisFrame;
    private static boolean skippingBackground;
    private static long lastThrottleLogMs;

    private PerformanceEngine() {
    }

    public static void configure(LanRenderConfig config) {
        backgroundThrottle = config.backgroundThrottle;
        adaptiveUploadBudget = config.adaptiveUploadBudget;
        maxUploadBytesPerFrame = Math.max(64, config.uploadBudgetKiB) * 1024;
    }

    public static boolean backgroundThrottle() {
        return backgroundThrottle;
    }

    public static boolean adaptiveUploadBudget() {
        return adaptiveUploadBudget;
    }

    public static int maxUploadBytesPerFrame() {
        return maxUploadBytesPerFrame;
    }

    /** Called at the start of LevelRenderer.renderLevel. */
    public static void beginFrame() {
        skippingBackground = false;
        frameStartNanos = System.nanoTime();
        frameActive = true;
        uploadBytesThisFrame = 0;
        uploadsThisFrame = 0;
    }

    /** Called at the normal return of LevelRenderer.renderLevel. */
    public static void endFrame() {
        if (!frameActive) {
            return;
        }
        frameActive = false;
        long elapsed = System.nanoTime() - frameStartNanos;
        if (elapsed > 1_000_000L && elapsed < 2_000_000_000L) {
            averageFrameNanos = (averageFrameNanos * 7L + elapsed) / 8L;
        }
    }

    /** True when the game window has no focus and world drawing can pause. */
    public static boolean shouldSkipRender() {
        if (!backgroundThrottle) {
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getWindow() == null) {
            return false;
        }
        if (minecraft.isWindowActive()) {
            return false;
        }
        if (!skippingBackground) {
            skippingBackground = true;
            long now = System.currentTimeMillis();
            if (now - lastThrottleLogMs >= LOG_INTERVAL_MS) {
                lastThrottleLogMs = now;
                LanRenderMod.LOGGER.info("Background throttle: window is not focused, world drawing is paused until refocus");
            }
        }
        return true;
    }

    /**
     * Reserves compact terrain upload bytes for the current frame. Returns
     * false when this chunk should stay on the stock VBO path until a later
     * frame has room.
     */
    public static boolean tryReserveUpload(int bytes) {
        if (!frameActive || bytes <= 0) {
            return true;
        }
        int budget = currentUploadBudget();
        if (uploadBytesThisFrame > 0 && uploadBytesThisFrame + bytes > budget) {
            return false;
        }
        // Always allow one chunk to make progress, even if it alone is larger
        // than the current budget.
        if (uploadBytesThisFrame == 0 && bytes > budget) {
            uploadBytesThisFrame = bytes;
        } else {
            uploadBytesThisFrame += bytes;
        }
        uploadsThisFrame++;
        return true;
    }

    public static int currentUploadBudget() {
        if (!adaptiveUploadBudget) {
            return maxUploadBytesPerFrame;
        }
        if (averageFrameNanos >= VERY_SLOW_FRAME_NS) {
            return Math.min(maxUploadBytesPerFrame, MIN_UPLOAD_BUDGET_BYTES);
        }
        if (averageFrameNanos >= SLOW_FRAME_NS) {
            return Math.min(maxUploadBytesPerFrame, 512 * 1024);
        }
        if (averageFrameNanos >= 16_666_667L) {
            return Math.min(maxUploadBytesPerFrame, 1024 * 1024);
        }
        return maxUploadBytesPerFrame;
    }

    public static boolean frameActive() {
        return frameActive;
    }

    public static int uploadBytesThisFrame() {
        return uploadBytesThisFrame;
    }

    public static int uploadsThisFrame() {
        return uploadsThisFrame;
    }

    public static double averageFrameMillis() {
        return averageFrameNanos / 1_000_000.0D;
    }
}
