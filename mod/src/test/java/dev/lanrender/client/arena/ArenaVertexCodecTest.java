package dev.lanrender.client.arena;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaVertexCodecTest {
    private static ByteBuffer rawBlock(float[][] positions, float[][] uvs, int[] colors,
                                       int[] blockLights, int[] skyLights) {
        int vertexCount = positions.length;
        ByteBuffer buffer = ByteBuffer.allocate(vertexCount * 32).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < vertexCount; i++) {
            buffer.putFloat(positions[i][0]).putFloat(positions[i][1]).putFloat(positions[i][2]);
            int color = colors[i];
            buffer.put((byte) (color >>> 24)).put((byte) (color >>> 16))
                    .put((byte) (color >>> 8)).put((byte) color);
            buffer.putFloat(uvs[i][0]).putFloat(uvs[i][1]);
            buffer.putShort((short) blockLights[i]).putShort((short) skyLights[i]);
            buffer.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0);
        }
        buffer.flip();
        return buffer;
    }

    @Test
    void packsVanillaBlockVertexIntoFourWords() {
        float[][] positions = {{0.0F, 0.0F, 0.0F}, {16.0F, 0.0F, 0.5F}, {16.0F, 16.0F, 0.5F}, {0.0F, 16.0F, 0.0F}};
        float[][] uvs = {{0.0F, 0.0F}, {1.0F, 0.0F}, {1.0F, 1.0F}, {0.0F, 1.0F}};
        int[] colors = {0x11223344, 0x55667788, 0x99AABBCC, 0xDDEEFF00};
        int[] blockLights = {0, 240, 128, 15};
        int[] skyLights = {240, 0, 64, 192};
        int vertexCount = 4;

        byte[] packed = ArenaVertexCodec.compressBlock(
                rawBlock(positions, uvs, colors, blockLights, skyLights), vertexCount, 33);
        assertNotNull(packed);
        assertEquals(vertexCount * 16, packed.length);
        assertTrue(packed.length < vertexCount * 32);

        ByteBuffer words = ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < vertexCount; i++) {
            assertEquals((byte) 33, packed[i * 16 + ArenaVertexCodec.SECTION_BYTE_OFFSET]);
            int word0 = words.getInt();
            int word1 = words.getInt();
            int word2 = words.getInt();
            int word3 = words.getInt();

            int qx = word0 & 0xFFF;
            int qy = (word0 >>> 12) & 0xFFF;
            int qz = ((word0 >>> 24) & 0xFF) | ((word1 & 0xF) << 8);
            assertEquals(positions[i][0], ArenaVertexCodec.decodePosition(qx), 0.004F);
            assertEquals(positions[i][1], ArenaVertexCodec.decodePosition(qy), 0.004F);
            assertEquals(positions[i][2], ArenaVertexCodec.decodePosition(qz), 0.004F);

            int color = colors[i];
            int expectedWord2 = ((color & 0xFF) << 24) | (((color >>> 8) & 0xFF) << 16)
                    | (((color >>> 16) & 0xFF) << 8) | ((color >>> 24) & 0xFF);
            assertEquals(expectedWord2, word2);

            int u = word3 & 0xFFFF;
            int v = (word3 >>> 16) & 0xFFFF;
            assertEquals(uvs[i][0], u / 65535.0F, 1.0F / 65535.0F);
            assertEquals(uvs[i][1], v / 65535.0F, 1.0F / 65535.0F);

            assertEquals(blockLights[i], (word1 >>> 4) & 0xFF);
            assertEquals(skyLights[i], (word1 >>> 12) & 0xFF);
            assertEquals(33, (word1 >>> 24) & 0xFF);
        }
    }

    @Test
    void positionsKeepAtLeastOneEighthBlockPrecision() {
        float[] samples = {-8.0F, -7.9921875F, -1.0F, 0.0F, 0.0625F, 0.5F, 15.5F, 16.0F, 23.9921875F, 24.0F};
        for (float value : samples) {
            int q = ArenaVertexCodec.quantizePosition(value);
            assertTrue(q >= 0 && q <= ArenaVertexCodec.POSITION_MAX);
            float decoded = ArenaVertexCodec.decodePosition(q);
            float tolerance = value == 24.0F ? 0.008F : 0.004F;
            assertEquals(value, decoded, tolerance, "value " + value);
        }
        assertEquals(0, ArenaVertexCodec.quantizePosition(-20.0F));
        assertEquals(ArenaVertexCodec.POSITION_MAX, ArenaVertexCodec.quantizePosition(40.0F));
        assertEquals(0, ArenaVertexCodec.quantizePosition(Float.NaN));
    }

    @Test
    void arbitraryPositionsRoundWithinHalfAStep() {
        float[] samples = {-7.9F, -3.3333F, 0.03F, 3.14159F, 15.999F, 23.5F};
        for (float value : samples) {
            float decoded = ArenaVertexCodec.decodePosition(ArenaVertexCodec.quantizePosition(value));
            assertEquals(value, decoded, 1.0F / 256.0F + 0.0001F, "value " + value);
        }
    }

    @Test
    void uvAndLightValuesClamp() {
        float[][] positions = {{0.0F, 0.0F, 0.0F}, {1.0F, 0.0F, 0.0F}, {1.0F, 1.0F, 0.0F}, {0.0F, 1.0F, 0.0F}};
        float[][] uvs = {{-0.0005F, 1.0005F}, {0.5F, 0.5F}, {0.5F, 0.5F}, {0.5F, 0.5F}};
        int[] colors = {0, 0, 0, 0};
        int[] blockLights = {300, 0, 0, 0};
        int[] skyLights = {0xFFFF, 0, 0, 0};
        byte[] packed = ArenaVertexCodec.compressBlock(
                rawBlock(positions, uvs, colors, blockLights, skyLights), 4, 7);
        assertNotNull(packed);
        ByteBuffer words = ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN);
        words.getInt();
        int word1 = words.getInt();
        words.getInt();
        int word3 = words.getInt();
        assertEquals(0, word3 & 0xFFFF);
        assertEquals(65535, (word3 >>> 16) & 0xFFFF);
        assertEquals(255, (word1 >>> 4) & 0xFF);
        assertEquals(255, (word1 >>> 12) & 0xFF);
        assertEquals(7, (word1 >>> 24) & 0xFF);
    }

    @Test
    void rejectsGeometryOutsideTheCompactRange() {
        float[][] farPosition = {{24.5F, 0.0F, 0.0F}, {0.0F, 0.0F, 0.0F}, {0.0F, 1.0F, 0.0F}, {1.0F, 0.0F, 0.0F}};
        float[][] uvs = {{0, 0}, {0, 0}, {0, 0}, {0, 0}};
        int[] zero = {0, 0, 0, 0};
        assertNull(ArenaVertexCodec.compressBlock(rawBlock(farPosition, uvs, zero, zero, zero), 4, 0));

        float[][] positions = {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}};
        float[][] badUv = {{1.5F, 0.5F}, {0, 0}, {0, 0}, {0, 0}};
        assertNull(ArenaVertexCodec.compressBlock(rawBlock(positions, badUv, zero, zero, zero), 4, 0));
    }

    @Test
    void rejectsUnsupportedVertexCountsAndBuffers() {
        ByteBuffer empty = ByteBuffer.allocate(0);
        assertNull(ArenaVertexCodec.compressBlock(null, 4, 0));
        assertNull(ArenaVertexCodec.compressBlock(empty, 6, 0));
        assertNull(ArenaVertexCodec.compressBlock(empty, 0, 0));
        assertNull(ArenaVertexCodec.compressBlock(empty, ArenaVertexCodec.MAX_VERTICES + 4, 0));
        assertNull(ArenaVertexCodec.compressBlock(ByteBuffer.allocate(32), 4, 0));
    }

    @Test
    void regionIndexPacksLocalXZYAndWrapsNegativeSections() {
        int index = ArenaRegionMath.sectionIndex(5, 2, 6);
        assertEquals(5, index & 7);
        assertEquals(6, (index >>> 3) & 7);
        assertEquals(2, (index >>> 6) & 3);
        assertEquals(255, ArenaRegionMath.sectionIndex(-1, -1, -1));
        assertEquals(-1, ArenaRegionMath.regionCoord(-1, 8));
        assertEquals(7, ArenaRegionMath.localCoord(-1, 8));
        assertEquals(128, ArenaRegionMath.regionOriginX(1));
        assertEquals(64, ArenaRegionMath.regionOriginY(1));
        assertEquals(-128, ArenaRegionMath.regionOriginX(-1));
    }

    @Test
    void allocatorHandlesInvalidCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new ArenaAllocator(0));
    }
}
