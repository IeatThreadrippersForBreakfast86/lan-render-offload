package dev.lanrender.client;

import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.lanrender.client.arena.NextTerrainRenderer;
import dev.lanrender.net.RemoteEngine;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;

import javax.annotation.Nullable;

/**
 * Selects the local terrain engine. The arena engine is the default; the
 * compact page engine stays available as the classic fallback.
 */
public final class TerrainEngine {
    private TerrainEngine() {
    }

    /** True while the new arena engine owns local terrain drawing. */
    public static boolean arenaSelected() {
        return RemoteEngine.get().arenaTerrainEnabled() && !NextTerrainRenderer.isDisabled();
    }

    public static void beginLayer(@Nullable RenderType renderType, double x, double y, double z) {
        if (arenaSelected()) {
            LocalTerrainRenderer.endLayer();
            NextTerrainRenderer.beginLayer(renderType, x, y, z);
            return;
        }
        NextTerrainRenderer.endLayer();
        if (RemoteEngine.get().localTerrainEnabled()) {
            LocalTerrainRenderer.beginLayer(renderType, x, y, z);
        } else {
            LocalTerrainRenderer.endLayer();
        }
    }

    public static void endLayer() {
        NextTerrainRenderer.endLayer();
        LocalTerrainRenderer.endLayer();
    }

    public static boolean isCurrentLayerActive() {
        if (arenaSelected()) {
            return NextTerrainRenderer.isCurrentLayerActive();
        }
        return RemoteEngine.get().localTerrainEnabled() && LocalTerrainRenderer.isCurrentLayerActive();
    }

    public static boolean enqueue(VertexBuffer buffer, float ox, float oy, float oz) {
        if (arenaSelected()) {
            return NextTerrainRenderer.enqueue(buffer, ox, oy, oz);
        }
        if (RemoteEngine.get().localTerrainEnabled()) {
            return LocalTerrainRenderer.enqueue(buffer, ox, oy, oz);
        }
        return false;
    }

    public static void flush(Matrix4f modelView, Matrix4f projection) {
        if (arenaSelected()) {
            NextTerrainRenderer.flush(modelView, projection);
        } else if (RemoteEngine.get().localTerrainEnabled()) {
            LocalTerrainRenderer.flush(modelView, projection);
        }
    }

    public static void requestInvalidate(VertexBuffer buffer) {
        NextTerrainRenderer.requestInvalidate(buffer);
        LocalTerrainRenderer.requestInvalidate(buffer);
    }

    public static void requestReset() {
        NextTerrainRenderer.requestReset();
        LocalTerrainRenderer.requestReset();
    }
}
