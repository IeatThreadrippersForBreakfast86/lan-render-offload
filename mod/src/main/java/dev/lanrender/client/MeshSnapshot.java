package dev.lanrender.client;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.lanrender.protocol.Protocol;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Immutable CPU copy of one mesh plus the attribute layout the receiver needs.
 * The original MeshData buffer is released right after it is drawn, so this
 * copy is required for offloaded draws and for cached static buffers.
 */
public final class MeshSnapshot {
    private static final byte[] EMPTY = new byte[0];

    public final VertexFormat format;
    public final List<Protocol.Element> elements;
    public final int vertexStride;
    public final int vertexCount;
    public final int explicitIndexCount;
    public final String primitiveMode;
    public final String indexMode;
    public final byte[] vertexData;
    public final byte[] indexData;
    public final boolean hasUV0;

    private MeshSnapshot(VertexFormat format, List<Protocol.Element> elements, int vertexStride,
                         int vertexCount, int explicitIndexCount, String primitiveMode, String indexMode,
                         byte[] vertexData, byte[] indexData, boolean hasUV0) {
        this.format = format;
        this.elements = elements;
        this.vertexStride = vertexStride;
        this.vertexCount = vertexCount;
        this.explicitIndexCount = explicitIndexCount;
        this.primitiveMode = primitiveMode;
        this.indexMode = indexMode;
        this.vertexData = vertexData;
        this.indexData = indexData;
        this.hasUV0 = hasUV0;
    }

    public static MeshSnapshot from(MeshData mesh) {
        MeshData.DrawState state = mesh.drawState();
        VertexFormat format = state.format();
        int stride = format.getVertexSize();
        int vertexCount = state.vertexCount();

        List<Protocol.Element> elements = new ArrayList<>();
        for (VertexFormatElement element : format.getElements()) {
            int usage = usageCode(element.usage());
            // Only attributes that the receiver understands are sent. Normals
            // and padding are not needed for the generic remote shader.
            if (usage != Protocol.USAGE_POSITION && usage != Protocol.USAGE_COLOR && usage != Protocol.USAGE_UV) {
                continue;
            }
            int offset = format.getOffset(element);
            int type = typeCode(element.type());
            if (offset < 0 || offset > 255 || element.count() > 255) {
                continue;
            }
            elements.add(new Protocol.Element(offset, type, usage, element.index(), element.count()));
        }

        int neededVertexBytes = Math.max(0, vertexCount * stride);
        byte[] vertexData = copyBuffer(mesh.vertexBuffer(), neededVertexBytes);

        byte[] indexData = EMPTY;
        int explicitIndexCount = 0;
        String indexMode = "NONE";
        ByteBuffer indexBuffer = mesh.indexBuffer();
        if (indexBuffer != null && state.indexCount() > 0) {
            int indexSize = state.indexType() == VertexFormat.IndexType.SHORT ? 2 : 4;
            indexData = copyBuffer(indexBuffer, state.indexCount() * indexSize);
            if (indexData.length > 0) {
                explicitIndexCount = state.indexCount();
                indexMode = state.indexType() == VertexFormat.IndexType.SHORT ? "SHORT" : "INT";
            }
        }

        return new MeshSnapshot(
                format,
                List.copyOf(elements),
                stride,
                vertexCount,
                explicitIndexCount,
                state.mode().name(),
                indexMode,
                vertexData,
                indexData,
                format.hasUV(0));
    }

    private static byte[] copyBuffer(ByteBuffer buffer, int needed) {
        if (buffer == null || needed <= 0) {
            return EMPTY;
        }
        ByteBuffer duplicate = buffer.duplicate();
        duplicate.rewind();
        int length = Math.min(needed, duplicate.remaining());
        if (length <= 0) {
            return EMPTY;
        }
        byte[] copy = new byte[length];
        duplicate.get(copy);
        return copy;
    }

    private static int usageCode(VertexFormatElement.Usage usage) {
        if (usage == VertexFormatElement.Usage.POSITION) {
            return Protocol.USAGE_POSITION;
        }
        if (usage == VertexFormatElement.Usage.NORMAL) {
            return Protocol.USAGE_NORMAL;
        }
        if (usage == VertexFormatElement.Usage.COLOR) {
            return Protocol.USAGE_COLOR;
        }
        if (usage == VertexFormatElement.Usage.UV) {
            return Protocol.USAGE_UV;
        }
        return Protocol.USAGE_GENERIC;
    }

    private static int typeCode(VertexFormatElement.Type type) {
        return switch (type) {
            case FLOAT -> Protocol.TYPE_FLOAT;
            case UBYTE -> Protocol.TYPE_UBYTE;
            case BYTE -> Protocol.TYPE_BYTE;
            case USHORT -> Protocol.TYPE_USHORT;
            case SHORT -> Protocol.TYPE_SHORT;
            case UINT -> Protocol.TYPE_UINT;
            case INT -> Protocol.TYPE_INT;
        };
    }
}
