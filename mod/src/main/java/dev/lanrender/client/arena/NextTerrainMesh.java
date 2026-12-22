package dev.lanrender.client.arena;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;

/**
 * Compact 16-byte copy of one terrain mesh, captured while the vanilla upload
 * data is still valid. The array is released after the arena upload.
 */
public final class NextTerrainMesh {
    final byte[] data;
    final int vertexCount;

    private NextTerrainMesh(byte[] data, int vertexCount) {
        this.data = data;
        this.vertexCount = vertexCount;
    }

    @Nullable
    public static NextTerrainMesh capture(@Nullable MeshData mesh) {
        if (mesh == null) {
            return null;
        }
        MeshData.DrawState state = mesh.drawState();
        if (state.format() != DefaultVertexFormat.BLOCK) {
            return null;
        }
        if (state.mode() != VertexFormat.Mode.QUADS) {
            return null;
        }
        if (mesh.indexBuffer() != null && state.indexCount() > 0) {
            return null;
        }
        int vertexCount = state.vertexCount();
        if (vertexCount <= 0 || vertexCount > ArenaVertexCodec.MAX_VERTICES || (vertexCount & 3) != 0) {
            return null;
        }
        ByteBuffer buffer = mesh.vertexBuffer();
        if (buffer == null) {
            return null;
        }
        byte[] compact = ArenaVertexCodec.compressBlock(buffer, vertexCount, 0);
        return compact == null ? null : new NextTerrainMesh(compact, vertexCount);
    }
}
