package dev.lanrender.chunky;

import dev.lanrender.LanRenderMod;

import java.lang.reflect.Method;
import java.util.function.Consumer;

/**
 * Reflection bridge to the optional Chunky mod API. The mod compiles and loads
 * without Chunky. Callers must check that the chunky mod is loaded first.
 *
 * <p>Chunky 1.4.23 reports progress as percent 0 to 100. This bridge converts it
 * to a 0 to 1 fraction for the cover screen.</p>
 */
public final class ChunkyBridge {
    public record Progress(String world, long chunks, boolean complete, float fractionPercent,
                           long etaSeconds, double rate) {
    }

    public interface Listener {
        void progress(Progress progress);

        void complete(String world);
    }

    private final Object api;
    private final Method isRunningMethod;
    private final Method startTaskMethod;
    private final Method subscribeProgressMethod;
    private final Method subscribeCompleteMethod;

    private ChunkyBridge(Object api, Method isRunningMethod, Method startTaskMethod,
                         Method subscribeProgressMethod, Method subscribeCompleteMethod) {
        this.api = api;
        this.isRunningMethod = isRunningMethod;
        this.startTaskMethod = startTaskMethod;
        this.subscribeProgressMethod = subscribeProgressMethod;
        this.subscribeCompleteMethod = subscribeCompleteMethod;
    }

    public static ChunkyBridge create() throws ReflectiveOperationException {
        Class<?> providerClass = Class.forName("org.popcraft.chunky.ChunkyProvider");
        Object chunky = providerClass.getMethod("get").invoke(null);
        if (chunky == null) {
            throw new IllegalStateException("Chunky is not ready");
        }
        Object api = chunky.getClass().getMethod("getApi").invoke(chunky);
        if (api == null) {
            throw new IllegalStateException("Chunky API is not available");
        }
        Class<?> apiClass = api.getClass();
        Method isRunning = apiClass.getMethod("isRunning", String.class);
        Method startTask = apiClass.getMethod("startTask",
                String.class, String.class, double.class, double.class, double.class, double.class, String.class);
        Method onProgress = apiClass.getMethod("onGenerationProgress", Consumer.class);
        Method onComplete = apiClass.getMethod("onGenerationComplete", Consumer.class);
        return new ChunkyBridge(api, isRunning, startTask, onProgress, onComplete);
    }

    public boolean isRunning(String world) {
        try {
            return Boolean.TRUE.equals(isRunningMethod.invoke(api, world));
        } catch (ReflectiveOperationException | RuntimeException e) {
            LanRenderMod.LOGGER.warn("Could not read Chunky task state: {}", e.toString());
            return false;
        }
    }

    public boolean startTask(String world, String shape, double centerX, double centerZ,
                             double radiusX, double radiusZ, String pattern) {
        try {
            return Boolean.TRUE.equals(startTaskMethod.invoke(api, world, shape, centerX, centerZ,
                    radiusX, radiusZ, pattern));
        } catch (ReflectiveOperationException | RuntimeException e) {
            LanRenderMod.LOGGER.warn("Could not start the Chunky task: {}", e.toString());
            return false;
        }
    }

    public void subscribe(Listener listener) throws ReflectiveOperationException {
        Class<?> progressClass = Class.forName("org.popcraft.chunky.api.event.task.GenerationProgressEvent");
        Method eventWorld = progressClass.getMethod("world");
        Method eventChunks = progressClass.getMethod("chunks");
        Method eventComplete = progressClass.getMethod("complete");
        Method eventProgress = progressClass.getMethod("progress");
        Method eventHours = progressClass.getMethod("hours");
        Method eventMinutes = progressClass.getMethod("minutes");
        Method eventSeconds = progressClass.getMethod("seconds");
        Method eventRate = progressClass.getMethod("rate");

        Class<?> completeClass = Class.forName("org.popcraft.chunky.api.event.task.GenerationCompleteEvent");
        Method completeWorld = completeClass.getMethod("world");

        Consumer<Object> progressConsumer = event -> {
            try {
                String world = (String) eventWorld.invoke(event);
                long chunks = ((Number) eventChunks.invoke(event)).longValue();
                boolean complete = Boolean.TRUE.equals(eventComplete.invoke(event));
                float reportedPercent = ((Number) eventProgress.invoke(event)).floatValue();
                long hours = ((Number) eventHours.invoke(event)).longValue();
                long minutes = ((Number) eventMinutes.invoke(event)).longValue();
                long seconds = ((Number) eventSeconds.invoke(event)).longValue();
                double rate = ((Number) eventRate.invoke(event)).doubleValue();
                float fraction = Math.max(0f, Math.min(1f, reportedPercent / 100f));
                long etaSeconds = -1L;
                if (!complete && rate > 0d && reportedPercent < 100f
                        && hours >= 0L && hours <= 100_000L
                        && minutes >= 0L && minutes < 60L
                        && seconds >= 0L && seconds < 60L) {
                    etaSeconds = hours * 3600L + minutes * 60L + seconds;
                }
                listener.progress(new Progress(world, chunks, complete, fraction, etaSeconds, rate));
            } catch (Throwable t) {
                LanRenderMod.LOGGER.warn("Could not read a Chunky progress event: {}", t.toString());
            }
        };
        Consumer<Object> completeConsumer = event -> {
            try {
                String world = (String) completeWorld.invoke(event);
                listener.complete(world);
            } catch (Throwable t) {
                LanRenderMod.LOGGER.warn("Could not read a Chunky complete event: {}", t.toString());
            }
        };
        subscribeProgressMethod.invoke(api, progressConsumer);
        subscribeCompleteMethod.invoke(api, completeConsumer);
    }
}
