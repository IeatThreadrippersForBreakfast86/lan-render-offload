package dev.lanrender.client;

import dev.lanrender.protocol.Protocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Original 20-byte compact vertex codec written for this mod's classic page
 * engine (the fallback when {@code terrainEngine} is {@code "classic"}).
 * Packs vanilla BLOCK-format terrain vertices into five 32-bit words.
 *
 * <p>Raw input is the vanilla 32-byte layout (or any layout that has position,
 * colour, UV0 and UV2). Output is five little-endian 32-bit words:</p>
 * <pre>
 *   word 0: position high bits  (x >> 10, y >> 10, z >> 10, 10 bits each)
 *   word 1: position low bits   (x &amp; 1023, y &amp; 1023, z &amp; 1023)
 *   word 2: RGBA colour          (4 x uint8)
 *   word 3: UV0                  (u uint16, v uint16)
 *   word 4: light + section      (block uint8, sky uint8, section uint8, 8 reserved)
 * </pre>
 *
 * <p>Position is quantised over [-8, 24] blocks, which covers every corner of
 * a 16x16x16 chunk section and small model overhangs. The local vertex shader
 * decodes these words back to floats.</p>
 */
final class TerrainVertexCodec {
    static final int VERTEX_BYTES = 20;
    static final int MAX_QUADS = 16384;
    static final int MAX_VERTICES = MAX_QUADS * 4;
    private static final int POS_MAX = (1 << 20) - 1;

    private TerrainVertexCodec() {
    }

    static boolean supports(Protocol.Element[] elements, int stride, int vertexCount, byte[] data,
                            String primitiveMode, int explicitIndexCount) {
        if (!"QUADS".equals(primitiveMode) || explicitIndexCount != 0) {
            return false;
        }
        if (vertexCount <= 0 || vertexCount > MAX_VERTICES || (vertexCount & 3) != 0) {
            return false;
        }
        if (stride <= 0 || data == null || (long) vertexCount * stride > data.length) {
            return false;
        }
        return layout(elements, stride) != null;
    }

    static byte[] compress(Protocol.Element[] elements, int stride, int vertexCount, byte[] data,
                           int sectionIndex) {
        if (!supports(elements, stride, vertexCount, data, "QUADS", 0)) {
            return null;
        }
        Layout layout = layout(elements, stride);
        if (layout == null) {
            return null;
        }
        byte[] out = new byte[vertexCount * VERTEX_BYTES];
        int outPos = 0;
        for (int i = 0; i < vertexCount; i++) {
            int base = i * stride;
            int pos = base + layout.posOffset;
            float x = readFloat(data, pos);
            float y = readFloat(data, pos + 4);
            float z = readFloat(data, pos + 8);
            // Out-of-range geometry cannot be represented exactly; reject the
            // mesh so that chunk keeps the stock draw path.
            if (!(x >= -8.0F && x <= 24.0F && y >= -8.0F && y <= 24.0F && z >= -8.0F && z <= 24.0F)) {
                return null;
            }
            int qx = quantizePosition(x);
            int qy = quantizePosition(y);
            int qz = quantizePosition(z);

            int word0 = ((qx >>> 10) & 0x3FF)
                    | (((qy >>> 10) & 0x3FF) << 10)
                    | (((qz >>> 10) & 0x3FF) << 20);
            int word1 = (qx & 0x3FF)
                    | ((qy & 0x3FF) << 10)
                    | ((qz & 0x3FF) << 20);

            int color = base + layout.colorOffset;
            int word2 = (data[color] & 0xFF)
                    | ((data[color + 1] & 0xFF) << 8)
                    | ((data[color + 2] & 0xFF) << 16)
                    | ((data[color + 3] & 0xFF) << 24);

            int uv = base + layout.uvOffset;
            float fu = readFloat(data, uv);
            float fv = readFloat(data, uv + 4);
            // Vanilla terrain UVs are inside the block atlas. Reject unusual
            // outside-atlas UVs instead of sampling the wrong atlas pixels.
            if (!(fu >= -0.001F && fu <= 1.001F && fv >= -0.001F && fv <= 1.001F)) {
                return null;
            }
            int u = quantizeUv(fu);
            int v = quantizeUv(fv);
            int word3 = u | (v << 16);

            int light = base + layout.lightOffset;
            int block = Math.min(255, readU16(data, light));
            int sky = Math.min(255, readU16(data, light + 2));
            int word4 = block | (sky << 8) | ((sectionIndex & 0xFF) << 16);

            writeInt(out, outPos, word0);
            writeInt(out, outPos + 4, word1);
            writeInt(out, outPos + 8, word2);
            writeInt(out, outPos + 12, word3);
            writeInt(out, outPos + 16, word4);
            outPos += VERTEX_BYTES;
        }
        return out;
    }

    /**
     * Packs a vanilla BLOCK-format vertex buffer (32-byte stride) directly,
     * without a 32-byte CPU copy or protocol element objects. Returns null if
     * the mesh has out-of-range geometry and must stay on the stock path.
     */
    static byte[] compressBlock(ByteBuffer buffer, int vertexCount, int sectionIndex) {
        if (buffer == null || vertexCount <= 0 || vertexCount > MAX_VERTICES || (vertexCount & 3) != 0) {
            return null;
        }
        ByteBuffer data = buffer.duplicate();
        data.order(ByteOrder.LITTLE_ENDIAN);
        data.rewind();
        if (data.remaining() < vertexCount * 32) {
            return null;
        }
        byte[] out = new byte[vertexCount * VERTEX_BYTES];
        int outPos = 0;
        for (int i = 0; i < vertexCount; i++) {
            int base = i * 32;
            float x = data.getFloat(base);
            float y = data.getFloat(base + 4);
            float z = data.getFloat(base + 8);
            if (!(x >= -8.0F && x <= 24.0F && y >= -8.0F && y <= 24.0F && z >= -8.0F && z <= 24.0F)) {
                return null;
            }
            int qx = quantizePosition(x);
            int qy = quantizePosition(y);
            int qz = quantizePosition(z);
            int word0 = ((qx >>> 10) & 0x3FF)
                    | (((qy >>> 10) & 0x3FF) << 10)
                    | (((qz >>> 10) & 0x3FF) << 20);
            int word1 = (qx & 0x3FF)
                    | ((qy & 0x3FF) << 10)
                    | ((qz & 0x3FF) << 20);
            // Vanilla BLOCK colour bytes are R, G, B, A in memory, which is
            // exactly the little-endian packed word the shader expects.
            int word2 = data.getInt(base + 12);
            float fu = data.getFloat(base + 16);
            float fv = data.getFloat(base + 20);
            if (!(fu >= -0.001F && fu <= 1.001F && fv >= -0.001F && fv <= 1.001F)) {
                return null;
            }
            int u = quantizeUv(fu);
            int v = quantizeUv(fv);
            int word3 = u | (v << 16);
            int block = Math.min(255, data.getShort(base + 24) & 0xFFFF);
            int sky = Math.min(255, data.getShort(base + 26) & 0xFFFF);
            int word4 = block | (sky << 8) | ((sectionIndex & 0xFF) << 16);
            writeInt(out, outPos, word0);
            writeInt(out, outPos + 4, word1);
            writeInt(out, outPos + 8, word2);
            writeInt(out, outPos + 12, word3);
            writeInt(out, outPos + 16, word4);
            outPos += VERTEX_BYTES;
        }
        return out;
    }

    private static int quantizePosition(float value) {
        float normalized = (value + 8.0F) / 32.0F;
        if (!(normalized > 0.0F)) {
            return 0;
        }
        if (normalized >= 1.0F) {
            return POS_MAX;
        }
        return Math.min(POS_MAX, (int) (normalized * POS_MAX + 0.5F));
    }

    private static int quantizeUv(float value) {
        if (!(value > 0.0F)) {
            return 0;
        }
        if (value >= 1.0F) {
            return 65535;
        }
        return Math.min(65535, (int) (value * 65535.0F + 0.5F));
    }

    private static Layout layout(Protocol.Element[] elements, int stride) {
        if (elements == null) {
            return null;
        }
        int pos = -1;
        int color = -1;
        int uv = -1;
        int light = -1;
        for (Protocol.Element element : elements) {
            if (element == null) {
                continue;
            }
            int offset = element.offset();
            if (element.usage() == Protocol.USAGE_POSITION
                    && element.type() == Protocol.TYPE_FLOAT && element.count() >= 3 && pos < 0
                    && offset >= 0 && offset + 12 <= stride) {
                pos = offset;
            } else if (element.usage() == Protocol.USAGE_COLOR
                    && element.type() == Protocol.TYPE_UBYTE && element.count() >= 4 && color < 0
                    && offset >= 0 && offset + 4 <= stride) {
                color = offset;
            } else if (element.usage() == Protocol.USAGE_UV && element.uvIndex() == 0
                    && element.type() == Protocol.TYPE_FLOAT && element.count() >= 2 && uv < 0
                    && offset >= 0 && offset + 8 <= stride) {
                uv = offset;
            } else if (element.usage() == Protocol.USAGE_UV && element.uvIndex() == 2
                    && (element.type() == Protocol.TYPE_SHORT || element.type() == Protocol.TYPE_USHORT)
                    && element.count() >= 2 && light < 0
                    && offset >= 0 && offset + 4 <= stride) {
                light = offset;
            }
        }
        if (pos < 0 || color < 0 || uv < 0 || light < 0) {
            return null;
        }
        return new Layout(pos, color, uv, light);
    }

    private static int readU16(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    private static float readFloat(byte[] data, int offset) {
        int bits = (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
        return Float.intBitsToFloat(bits);
    }

    private static void writeInt(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
        data[offset + 2] = (byte) (value >>> 16);
        data[offset + 3] = (byte) (value >>> 24);
    }

    private record Layout(int posOffset, int colorOffset, int uvOffset, int lightOffset) {
    }
}
