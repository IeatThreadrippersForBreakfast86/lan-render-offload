package dev.lanrender.client.arena;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ArenaAllocatorTest {
    @Test
    void allocatesFirstFitAndReusesReleasedSpace() {
        ArenaAllocator allocator = new ArenaAllocator(1000);
        assertEquals(0, allocator.allocate(100));
        assertEquals(100, allocator.allocate(100));
        assertEquals(200, allocator.used());

        allocator.release(100, 100);
        assertEquals(100, allocator.allocate(200));
        assertEquals(300, allocator.used());
        assertEquals(-1, allocator.allocate(701));
    }

    @Test
    void releaseCoalescesBothNeighbours() {
        ArenaAllocator allocator = new ArenaAllocator(301);
        assertEquals(0, allocator.allocate(100));
        assertEquals(100, allocator.allocate(100));
        assertEquals(200, allocator.allocate(100));
        assertEquals(300, allocator.allocate(1));

        allocator.release(100, 100);
        allocator.release(0, 100);
        allocator.release(200, 100);
        assertEquals(1, allocator.used());
        assertEquals(1, allocator.freeRangeCount());
        assertEquals(0, allocator.allocate(300));
        assertEquals(-1, allocator.allocate(1));
    }

    @Test
    void growthAddsTailSpaceForALargeChunk() {
        ArenaAllocator allocator = new ArenaAllocator(100);
        assertEquals(0, allocator.allocate(60));
        assertEquals(-1, allocator.allocate(80));

        allocator.growTo(200);
        assertEquals(200, allocator.capacity());
        // The old trailing range and the new tail merge, so the fit starts at 60.
        assertEquals(60, allocator.allocate(80));
        assertEquals(140, allocator.used());
        assertEquals(-1, allocator.allocate(61));
    }

    @Test
    void growthMergesWithTrailingFreeRange() {
        ArenaAllocator allocator = new ArenaAllocator(100);
        assertEquals(0, allocator.allocate(40));
        allocator.release(0, 40);
        allocator.growTo(150);
        assertEquals(1, allocator.freeRangeCount());
        assertEquals(0, allocator.allocate(120));
        assertEquals(120, allocator.used());
    }

    @Test
    void ignoresInvalidRelease() {
        ArenaAllocator allocator = new ArenaAllocator(100);
        assertEquals(0, allocator.allocate(30));
        allocator.release(-1, 10);
        allocator.release(90, 20);
        allocator.release(0, 0);
        assertEquals(30, allocator.used());
        assertEquals(30, allocator.allocate(70));
        assertEquals(100, allocator.used());
        assertEquals(-1, allocator.allocate(1));
    }
}
