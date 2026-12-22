package dev.lanrender.client.arena;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Original 16-byte terrain vertex format for the arena engine.
 *
 * <p>One vertex is four little-endian 32-bit words:</p>
 * <pre>
 *   word 0: x (12 bits) | y (12 bits) &lt;&lt; 12 | z low 8 bits &lt;&lt; 24
 *   word 1: z high 4 bits | block light &lt;&lt; 4 | sky light &lt;&lt; 12
 *           | section index &lt;&lt; 24
 *   word 2: RGBA colour, bytes R, G, B, A
 *   word 3: u (16 bits) | v (16 bits) &lt;&lt; 16
 * </pre>
 *
 * <p>Positions cover [-8, 24] blocks with 1/128 block steps. That is finer
 * than the 1/16 block model grid. The section index is one byte at offset 7
 * inside each vertex, so a whole region can share one origin uniform.</p>
 */
final class ArenaVertexCodec {
    static final int VERTEX_BYTES = 16;
    static final int MAX_QUADS = 16384;
    static final int MAX_VERTICES = MAX_QUADS * 4;
    static final int POSITION_BITS = 12;
    static final int POSITION_MASK = (1 << POSITION_BITS) - 1;
    static final int POSITION_MAX = POSITION_MASK;
    static final float POSITION_BIAS = 8.0F;
    static final float POSITION_SCALE = 128.0F;
    static final float POSITION_LIMIT = 24.0F;
    static final int UV_MAX = 65535;
    static final int SECTION_BYTE_OFFSET = 7;

    private ArenaVertexCodec() {
    }

    /**
     * Packs a vanilla BLOCK-format buffer (32-byte stride) directly into the
     * 16-byte format. Returns null for geometry that cannot be represented.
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
            if (!(x >= -POSITION_BIAS && x <= POSITION_LIMIT
                    && y >= -POSITION_BIAS && y <= POSITION_LIMIT
                    && z >= -POSITION_BIAS && z <= POSITION_LIMIT)) {
                return null;
            }
            int qx = quantizePosition(x);
            int qy = quantizePosition(y);
            int qz = quantizePosition(z);

            float u = data.getFloat(base + 16);
            float v = data.getFloat(base + 20);
            if (!(u >= -0.001F && u <= 1.001F && v >= -0.001F && v <= 1.001F)) {
                return null;
            }
            int qu = quantizeUv(u);
            int qv = quantizeUv(v);

            int blockLight = Math.min(255, data.getShort(base + 24) & 0xFFFF);
            int skyLight = Math.min(255, data.getShort(base + 26) & 0xFFFF);

            int word0 = qx | (qy << 12) | ((qz & 0xFF) << 24);
            int word1 = ((qz >>> 8) & 0xF)
                    | (blockLight << 4)
                    | (skyLight << 12)
                    | ((sectionIndex & 0xFF) << 24);
            int word2 = data.getInt(base + 12);
            int word3 = qu | (qv << 16);

            writeInt(out, outPos, word0);
            writeInt(out, outPos + 4, word1);
            writeInt(out, outPos + 8, word2);
            writeInt(out, outPos + 12, word3);
            outPos += VERTEX_BYTES;
        }
        return out;
    }

    static int quantizePosition(float value) {
        float scaled = (value + POSITION_BIAS) * POSITION_SCALE;
        if (!(scaled > 0.0F)) {
            return 0;
        }
        if (scaled >= POSITION_MAX) {
            return POSITION_MAX;
        }
        return Math.min(POSITION_MAX, Math.round(scaled));
    }

    static int quantizeUv(float value) {
        if (!(value > 0.0F)) {
            return 0;
        }
        if (value >= 1.0F) {
            return UV_MAX;
        }
        return Math.min(UV_MAX, (int) (value * UV_MAX + 0.5F));
    }

    static float decodePosition(int q) {
        return q / POSITION_SCALE - POSITION_BIAS;
    }

    private static void writeInt(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
        data[offset + 2] = (byte) (value >>> 16);
        data[offset + 3] = (byte) (value >>> 24);
    }
}
