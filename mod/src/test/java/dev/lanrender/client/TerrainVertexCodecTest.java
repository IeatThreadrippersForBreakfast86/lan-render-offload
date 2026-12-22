package dev.lanrender.client;

import dev.lanrender.protocol.Protocol;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainVertexCodecTest {
    private static final Protocol.Element[] BLOCK_ELEMENTS = {
            new Protocol.Element(0, Protocol.TYPE_FLOAT, Protocol.USAGE_POSITION, 0, 3),
            new Protocol.Element(12, Protocol.TYPE_UBYTE, Protocol.USAGE_COLOR, 0, 4),
            new Protocol.Element(16, Protocol.TYPE_FLOAT, Protocol.USAGE_UV, 0, 2),
            new Protocol.Element(24, Protocol.TYPE_SHORT, Protocol.USAGE_UV, 2, 2),
            new Protocol.Element(28, Protocol.TYPE_BYTE, Protocol.USAGE_NORMAL, 0, 3)
    };

    @Test
    void compressesVanillaBlockVerticesToTwentyBytes() {
        int stride = 32;
        int vertexCount = 4;
        ByteBuffer rawBuffer = ByteBuffer.allocate(stride * vertexCount).order(ByteOrder.LITTLE_ENDIAN);
        float[][] positions = {{0.0F, 0.0F, 0.0F}, {16.0F, 0.0F, 0.5F}, {16.0F, 16.0F, 0.5F}, {0.0F, 16.0F, 0.0F}};
        float[][] uvs = {{0.0F, 0.0F}, {1.0F, 0.0F}, {1.0F, 1.0F}, {0.0F, 1.0F}};
        int[] colors = {0x11223344, 0x55667788, 0x99AABBCC, 0xDDEEFF00};
        int[] blockLights = {0, 240, 128, 15};
        int[] skyLights = {240, 0, 64, 192};

        for (int i = 0; i < vertexCount; i++) {
            rawBuffer.putFloat(positions[i][0]);
            rawBuffer.putFloat(positions[i][1]);
            rawBuffer.putFloat(positions[i][2]);
            int color = colors[i];
            rawBuffer.put((byte) (color >>> 24));
            rawBuffer.put((byte) (color >>> 16));
            rawBuffer.put((byte) (color >>> 8));
            rawBuffer.put((byte) color);
            rawBuffer.putFloat(uvs[i][0]);
            rawBuffer.putFloat(uvs[i][1]);
            rawBuffer.putShort((short) blockLights[i]);
            rawBuffer.putShort((short) skyLights[i]);
            rawBuffer.put((byte) 1);
            rawBuffer.put((byte) 2);
            rawBuffer.put((byte) 3);
            rawBuffer.put((byte) 0);
        }
        byte[] raw = rawBuffer.array();
        assertTrue(TerrainVertexCodec.supports(BLOCK_ELEMENTS, stride, vertexCount, raw, "QUADS", 0));

        byte[] packed = TerrainVertexCodec.compress(BLOCK_ELEMENTS, stride, vertexCount, raw, 33);
        assertNotNull(packed);
        assertEquals(vertexCount * 20, packed.length);
        assertEquals(raw.length * 5 / 8, packed.length);
        assertArrayEquals(packed, TerrainVertexCodec.compressBlock(ByteBuffer.wrap(raw), vertexCount, 33));

        ByteBuffer words = ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < vertexCount; i++) {
            int word0 = words.getInt();
            int word1 = words.getInt();
            int word2 = words.getInt();
            int word3 = words.getInt();
            int word4 = words.getInt();

            int qx = ((word0 & 0x3FF) << 10) | (word1 & 0x3FF);
            int qy = (((word0 >>> 10) & 0x3FF) << 10) | ((word1 >>> 10) & 0x3FF);
            int qz = (((word0 >>> 20) & 0x3FF) << 10) | ((word1 >>> 20) & 0x3FF);
            float x = (qx / 1048575.0F) * 32.0F - 8.0F;
            float y = (qy / 1048575.0F) * 32.0F - 8.0F;
            float z = (qz / 1048575.0F) * 32.0F - 8.0F;
            assertEquals(positions[i][0], x, 0.001F);
            assertEquals(positions[i][1], y, 0.001F);
            assertEquals(positions[i][2], z, 0.001F);

            int color = colors[i];
            int expectedWord2 = ((color & 0xFF) << 24) | (((color >>> 8) & 0xFF) << 16)
                    | (((color >>> 16) & 0xFF) << 8) | ((color >>> 24) & 0xFF);
            assertEquals(expectedWord2, word2);
            int u = word3 & 0xFFFF;
            int v = (word3 >>> 16) & 0xFFFF;
            assertEquals(uvs[i][0], u / 65535.0F, 1.0F / 65535.0F);
            assertEquals(uvs[i][1], v / 65535.0F, 1.0F / 65535.0F);
            assertEquals(blockLights[i], word4 & 0xFF);
            assertEquals(skyLights[i], (word4 >>> 8) & 0xFF);
            assertEquals(33, (word4 >>> 16) & 0xFF);
        }
    }

    @Test
    void clampsNearRangeUvAndLightValues() {
        int stride = 32;
        ByteBuffer rawBuffer = ByteBuffer.allocate(stride * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 4; i++) {
            rawBuffer.putFloat(-7.0F).putFloat(23.0F).putFloat(15.5F);
            rawBuffer.put((byte) 1).put((byte) 2).put((byte) 3).put((byte) 4);
            rawBuffer.putFloat(-0.0005F).putFloat(1.0005F);
            rawBuffer.putShort((short) 300).putShort((short) 0xFFFF);
            rawBuffer.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0);
        }
        byte[] packed = TerrainVertexCodec.compress(BLOCK_ELEMENTS, stride, 4, rawBuffer.array(), 0);
        assertNotNull(packed);
        ByteBuffer words = ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN);
        words.getInt();
        words.getInt();
        words.getInt();
        int word3 = words.getInt();
        int word4 = words.getInt();
        assertEquals(0, word3 & 0xFFFF);
        assertEquals(65535, (word3 >>> 16) & 0xFFFF);
        assertEquals(255, word4 & 0xFF);
        assertEquals(255, (word4 >>> 8) & 0xFF);
        assertEquals(0, (word4 >>> 16) & 0xFF);
    }

    @Test
    void rejectsOutOfRangePositionsAndUv() {
        int stride = 32;
        byte[] raw = new byte[stride * 4];
        ByteBuffer buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 4; i++) {
            buffer.putFloat(i == 0 ? 30.0F : 1.0F).putFloat(1.0F).putFloat(1.0F);
            buffer.put((byte) 1).put((byte) 2).put((byte) 3).put((byte) 4);
            buffer.putFloat(0.5F).putFloat(0.5F);
            buffer.putShort((short) 0).putShort((short) 0);
            buffer.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0);
        }
        assertNull(TerrainVertexCodec.compress(BLOCK_ELEMENTS, stride, 4, raw, 0));

        ByteBuffer uvOut = ByteBuffer.wrap(new byte[stride * 4]).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 4; i++) {
            uvOut.putFloat(1.0F).putFloat(1.0F).putFloat(1.0F);
            uvOut.put((byte) 1).put((byte) 2).put((byte) 3).put((byte) 4);
            uvOut.putFloat(i == 0 ? 1.5F : 0.5F).putFloat(0.5F);
            uvOut.putShort((short) 0).putShort((short) 0);
            uvOut.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0);
        }
        assertNull(TerrainVertexCodec.compress(BLOCK_ELEMENTS, stride, 4, uvOut.array(), 0));
    }

    @Test
    void rejectsUnsupportedMeshes() {
        int stride = 32;
        byte[] raw = new byte[stride * 8];
        assertFalse(TerrainVertexCodec.supports(BLOCK_ELEMENTS, stride, 8, raw, "TRIANGLES", 0));
        assertFalse(TerrainVertexCodec.supports(BLOCK_ELEMENTS, stride, 8, raw, "QUADS", 12));
        assertFalse(TerrainVertexCodec.supports(BLOCK_ELEMENTS, stride, 6, raw, "QUADS", 0));
        assertFalse(TerrainVertexCodec.supports(BLOCK_ELEMENTS, stride, TerrainVertexCodec.MAX_VERTICES + 4,
                new byte[0], "QUADS", 0));
        Protocol.Element[] noLight = {
                BLOCK_ELEMENTS[0], BLOCK_ELEMENTS[1], BLOCK_ELEMENTS[2], BLOCK_ELEMENTS[4]
        };
        assertFalse(TerrainVertexCodec.supports(noLight, stride, 8, raw, "QUADS", 0));
        assertNull(TerrainVertexCodec.compress(noLight, stride, 8, raw, 0));
        assertNull(TerrainVertexCodec.compress(BLOCK_ELEMENTS, stride, 8, new byte[10], 0));
    }

    @Test
    void regionMathWrapsNegativeSectionCoordinates() {
        assertEquals(-1, TerrainRegionMath.regionCoord(-1, 8));
        assertEquals(7, TerrainRegionMath.localCoord(-1, 8));
        assertEquals(-1, TerrainRegionMath.regionCoord(-1, 4));
        assertEquals(3, TerrainRegionMath.localCoord(-1, 4));
        assertEquals(255, TerrainRegionMath.sectionIndex(-1, -1, -1));
        assertEquals(0, TerrainRegionMath.sectionIndex(8, 4, 8));
        assertEquals(128, TerrainRegionMath.regionOriginX(1));
        assertEquals(64, TerrainRegionMath.regionOriginY(1));
        assertEquals(-128, TerrainRegionMath.regionOriginX(-1));
    }

    @Test
    void sectionIndexMatchesShaderBitLayout() {
        int index = TerrainRegionMath.sectionIndex(5, 2, 6);
        assertEquals(5, index & 7);
        assertEquals(6, (index >>> 3) & 7);
        assertEquals(2, (index >>> 6) & 3);
    }
}
