package dev.lanrender.client;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.lanrender.LanRenderConfig;
import dev.lanrender.LanRenderMod;
import dev.lanrender.chunky.ChunkyAutoPregen;
import dev.lanrender.net.RemoteEngine;
import net.minecraft.client.Minecraft;

import java.util.Locale;

/**
 * LanRender custom local engine controls frame work so the A8-6410 stays
 * responsive without lowering video quality.
 *
 * <p>It does three things:</p>
 * <ul>
 *   <li>Skips world rendering while the window is not focused, so an idle
 *   alt-tabbed game does not burn CPU or shared GPU memory bandwidth.</li>
 *   <li>Tracks a moving average of the full frame interval between level
 *   render starts, so a dropped frame lowers the upload budget even when the
 *   render step itself was short.</li>
 *   <li>Limits how many compact terrain bytes are copied to GPU pages in one
 *   frame. A chunk that waits keeps its normal Minecraft VBO and draws with
 *   the stock path for that frame, so the picture is unchanged. When frames
 *   get slow, the budget shrinks to avoid upload spikes.</li>
 *   <li>Optional A/B timing mode alternates 10 seconds of the custom terrain
 *   engine with 10 seconds of the stock terrain path and writes frame-time
 *   summaries to the log.</li>
 * </ul>
 */
public final class PerformanceEngine {
    private static final int MIN_UPLOAD_BUDGET_BYTES = 128 * 1024;
    private static final long NEAR_TARGET_FRAME_NS = 17_500_000L;
    private static final long SLOW_FRAME_NS = 19_000_000L;
    private static final long VERY_SLOW_FRAME_NS = 28_000_000L;
    private static final long MAX_FRAME_INTERVAL_NS = 250_000_000L;
    private static final long LOG_INTERVAL_MS = 60_000L;
    private static final long AB_PHASE_NANOS = 10_000_000_000L;
    private static final long AB_MIN_FRAME_NANOS = 1_000_000L;
    private static final long AB_MAX_FRAME_NANOS = 1_000_000_000L;

    private static volatile boolean backgroundThrottle = true;
    private static volatile boolean adaptiveUploadBudget = true;
    private static volatile int maxUploadBytesPerFrame = 2 * 1024 * 1024;
    private static volatile boolean abTiming;
    private static volatile boolean abCustomPhase = true;

    private static long averageFrameNanos = 16_666_667L;
    private static long lastFrameStartNanos;
    private static boolean frameActive;
    private static int uploadBytesThisFrame;
    private static int uploadsThisFrame;
    private static boolean skippingBackground;
    private static long lastThrottleLogMs;

    private static long abLastFrameStartNanos;
    private static long abPhaseActiveNanos;
    private static int abPhaseFrames;
    private static long abPhaseSumNanos;
    private static long abPhaseMinNanos;
    private static long abPhaseMaxNanos;
    private static int abCustomFrames;
    private static long abCustomSumNanos;
    private static int abStockFrames;
    private static long abStockSumNanos;

    private PerformanceEngine() {
    }

    public static void configure(LanRenderConfig config) {
        backgroundThrottle = config.backgroundThrottle;
        adaptiveUploadBudget = config.adaptiveUploadBudget;
        maxUploadBytesPerFrame = Math.max(64, config.uploadBudgetKiB) * 1024;
        abTiming = config.abTiming && RemoteEngine.get().localTerrainEnabled();
        resetAbTiming();
        if (config.abTiming && !abTiming) {
            LanRenderMod.LOGGER.warn("A/B timing needs local terrain mode (enabled=false, localOptimizations=true, localTerrainBatching=true, no Sodium/Embeddium). A/B timing is off.");
        } else if (abTiming) {
            LanRenderMod.LOGGER.info("A/B timing mode on: alternates 10 s custom engine and 10 s stock terrain, then logs frame times");
        }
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
        long now = System.nanoTime();
        if (abTiming) {
            recordAbFrameStart(now);
        }
        if (!frameActive && lastFrameStartNanos != 0L) {
            long frameInterval = now - lastFrameStartNanos;
            // Ignore long gaps from menus, world loads, or a refocus after
            // background throttle.
            if (frameInterval >= AB_MIN_FRAME_NANOS && frameInterval <= MAX_FRAME_INTERVAL_NS) {
                averageFrameNanos = (averageFrameNanos * 7L + frameInterval) / 8L;
            }
        }
        lastFrameStartNanos = now;
        frameActive = true;
        uploadBytesThisFrame = 0;
        uploadsThisFrame = 0;
    }

    /** True when the custom terrain renderer may draw this frame. */
    public static boolean customTerrainActive() {
        return !abTiming || abCustomPhase;
    }

    /** Clears A/B phase counters and starts again with the custom engine. */
    public static void resetAbTiming() {
        abCustomPhase = true;
        abLastFrameStartNanos = 0L;
        abPhaseActiveNanos = 0L;
        abPhaseFrames = 0;
        abPhaseSumNanos = 0L;
        abPhaseMinNanos = 0L;
        abPhaseMaxNanos = 0L;
        abCustomFrames = 0;
        abCustomSumNanos = 0L;
        abStockFrames = 0;
        abStockSumNanos = 0L;
        averageFrameNanos = 16_666_667L;
        lastFrameStartNanos = 0L;
    }

    /** Resets A/B counters on the render thread, for example when a world loads. */
    public static void requestResetAbTiming() {
        if (RenderSystem.isOnRenderThread()) {
            resetAbTiming();
        } else {
            RenderSystem.recordRenderCall(PerformanceEngine::resetAbTiming);
        }
    }

    private static void recordAbFrameStart(long now) {
        if (abLastFrameStartNanos != 0L) {
            long interval = now - abLastFrameStartNanos;
            if (interval >= AB_MIN_FRAME_NANOS && interval < AB_MAX_FRAME_NANOS) {
                abPhaseFrames++;
                abPhaseSumNanos += interval;
                if (abPhaseMinNanos == 0L || interval < abPhaseMinNanos) {
                    abPhaseMinNanos = interval;
                }
                if (interval > abPhaseMaxNanos) {
                    abPhaseMaxNanos = interval;
                }
                abPhaseActiveNanos += interval;
                if (abPhaseActiveNanos >= AB_PHASE_NANOS) {
                    finishAbPhase();
                }
            }
        }
        abLastFrameStartNanos = now;
    }

    private static void finishAbPhase() {
        if (abPhaseFrames > 0) {
            boolean custom = abCustomPhase;
            String phaseName = custom ? "custom engine" : "stock terrain";
            LanRenderMod.LOGGER.info("A/B timing {}: {} frames, avg {} ms, min {} ms, max {} ms",
                    phaseName, abPhaseFrames, formatMillis(abPhaseSumNanos / (double) abPhaseFrames),
                    formatNanos(abPhaseMinNanos), formatNanos(abPhaseMaxNanos));
            if (custom) {
                abCustomFrames += abPhaseFrames;
                abCustomSumNanos += abPhaseSumNanos;
            } else {
                abStockFrames += abPhaseFrames;
                abStockSumNanos += abPhaseSumNanos;
            }
            if (abCustomFrames > 0 && abStockFrames > 0) {
                double customAvg = abCustomSumNanos / (double) abCustomFrames;
                double stockAvg = abStockSumNanos / (double) abStockFrames;
                double diff = stockAvg - customAvg;
                String verdict;
                if (diff >= 0.0D) {
                    double pct = stockAvg > 0.0D ? diff / stockAvg * 100.0D : 0.0D;
                    verdict = "custom is " + formatMillis(diff) + " ms lower (" + formatNumber(pct) + "% lower)";
                } else {
                    double pct = stockAvg > 0.0D ? -diff / stockAvg * 100.0D : 0.0D;
                    verdict = "custom is " + formatMillis(-diff) + " ms higher (" + formatNumber(pct) + "% higher)";
                }
                LanRenderMod.LOGGER.info("A/B summary: custom {} ms vs stock {} ms; {} over {} custom and {} stock frames",
                        formatMillis(customAvg), formatMillis(stockAvg), verdict, abCustomFrames, abStockFrames);
            }
        }
        abCustomPhase = !abCustomPhase;
        abPhaseActiveNanos = 0L;
        abPhaseFrames = 0;
        abPhaseSumNanos = 0L;
        abPhaseMinNanos = 0L;
        abPhaseMaxNanos = 0L;
    }

    private static String formatNanos(long nanos) {
        return formatMillis((double) nanos);
    }

    private static String formatMillis(double nanos) {
        return formatNumber(nanos / 1_000_000.0D);
    }

    private static String formatNumber(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    /** Called at the normal return of LevelRenderer.renderLevel. */
    public static void endFrame() {
        if (!frameActive) {
            return;
        }
        frameActive = false;
    }

    /** True when world drawing can pause: cover screen active or window has no focus. */
    public static boolean shouldSkipRender() {
        if (ChunkyAutoPregen.isPreparing()) {
            return true;
        }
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
        if (averageFrameNanos >= NEAR_TARGET_FRAME_NS) {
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

    public static boolean abTimingEnabled() {
        return abTiming;
    }
}
