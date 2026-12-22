package dev.lanrender.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;

/**
 * Compact 20-byte copy of one terrain mesh captured while the upload data is
 * still valid. In local mode this replaces the larger 32-byte MeshSnapshot so
 * new chunk uploads do not copy protocol elements or index data.
 *
 * <p>The section index is filled in later, when the layer draw knows the chunk
 * section. The array is dropped after it has been uploaded to a GPU page.</p>
 */
public final class LocalTerrainMesh {
    final byte[] data;
    final int vertexCount;

    private LocalTerrainMesh(byte[] data, int vertexCount) {
        this.data = data;
        this.vertexCount = vertexCount;
    }

    @Nullable
    public static LocalTerrainMesh capture(@Nullable MeshData mesh) {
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
        // Matches the previous codec rule: explicit indices keep the stock path.
        if (mesh.indexBuffer() != null && state.indexCount() > 0) {
            return null;
        }
        int vertexCount = state.vertexCount();
        if (vertexCount <= 0 || vertexCount > TerrainVertexCodec.MAX_VERTICES || (vertexCount & 3) != 0) {
            return null;
        }
        ByteBuffer buffer = mesh.vertexBuffer();
        if (buffer == null) {
            return null;
        }
        byte[] compact = TerrainVertexCodec.compressBlock(buffer, vertexCount, 0);
        return compact == null ? null : new LocalTerrainMesh(compact, vertexCount);
    }
}
