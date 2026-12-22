package dev.lanrender.client;

/**
 * Region layout for the local compact terrain renderer.
 *
 * <p>Sections are grouped into 8 x 4 x 8 section regions (128 x 64 x 128
 * blocks). Each region has one origin uniform, and every vertex stores its
 * 8-bit section index inside the region. This keeps chunk coordinates small
 * enough for 20-byte vertices and removes the per-chunk ChunkOffset uniform
 * update from the draw loop.</p>
 */
final class TerrainRegionMath {
    static final int REGION_SECTIONS_X = 8;
    static final int REGION_SECTIONS_Y = 4;
    static final int REGION_SECTIONS_Z = 8;

    private TerrainRegionMath() {
    }

    static int regionCoord(int sectionCoord, int sectionsPerRegion) {
        return Math.floorDiv(sectionCoord, sectionsPerRegion);
    }

    static int localCoord(int sectionCoord, int sectionsPerRegion) {
        return Math.floorMod(sectionCoord, sectionsPerRegion);
    }

    /**
     * Encodes a section coordinate inside its region: x in bits 0..2, z in bits
     * 3..5, y in bits 6..7. The vertex shader decodes the same layout.
     */
    static int sectionIndex(int sectionX, int sectionY, int sectionZ) {
        int lx = localCoord(sectionX, REGION_SECTIONS_X);
        int ly = localCoord(sectionY, REGION_SECTIONS_Y);
        int lz = localCoord(sectionZ, REGION_SECTIONS_Z);
        return lx | (lz << 3) | (ly << 6);
    }

    static int regionOriginX(int regionX) {
        return regionX * REGION_SECTIONS_X * 16;
    }

    static int regionOriginY(int regionY) {
        return regionY * REGION_SECTIONS_Y * 16;
    }

    static int regionOriginZ(int regionZ) {
        return regionZ * REGION_SECTIONS_Z * 16;
    }
}
