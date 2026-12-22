package dev.lanrender.client.arena;

/**
 * Region layout for the arena engine: 8 x 4 x 8 sections per region
 * (128 x 64 x 128 blocks). The section index packs local x, z and y into one
 * byte, which is stored in byte 7 of every 16-byte vertex.
 */
final class ArenaRegionMath {
    static final int SECTIONS_X = 8;
    static final int SECTIONS_Y = 4;
    static final int SECTIONS_Z = 8;

    private ArenaRegionMath() {
    }

    static int regionCoord(int sectionCoord, int sectionsPerRegion) {
        return Math.floorDiv(sectionCoord, sectionsPerRegion);
    }

    static int localCoord(int sectionCoord, int sectionsPerRegion) {
        return Math.floorMod(sectionCoord, sectionsPerRegion);
    }

    static int sectionIndex(int sectionX, int sectionY, int sectionZ) {
        int lx = localCoord(sectionX, SECTIONS_X);
        int ly = localCoord(sectionY, SECTIONS_Y);
        int lz = localCoord(sectionZ, SECTIONS_Z);
        return lx | (lz << 3) | (ly << 6);
    }

    static int regionOriginX(int regionX) {
        return regionX * SECTIONS_X * 16;
    }

    static int regionOriginY(int regionY) {
        return regionY * SECTIONS_Y * 16;
    }

    static int regionOriginZ(int regionZ) {
        return regionZ * SECTIONS_Z * 16;
    }
}
