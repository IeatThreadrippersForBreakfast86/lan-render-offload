package dev.lanrender.client.arena;

/**
 * First-fit range allocator for one GPU region arena.
 *
 * <p>Free ranges are kept sorted by start vertex. Adjacent ranges merge on
 * release and on growth, so an arena that is mostly empty still accepts a
 * large chunk without a new GPU buffer. The allocator uses primitive arrays
 * only, so steady-state chunk updates create no helper objects.</p>
 */
public final class ArenaAllocator {
    private int capacity;
    private int used;
    private int[] freeStart = new int[8];
    private int[] freeLength = new int[8];
    private int freeCount;

    public ArenaAllocator(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.capacity = capacity;
        this.freeStart[0] = 0;
        this.freeLength[0] = capacity;
        this.freeCount = 1;
    }

    public int capacity() {
        return capacity;
    }

    public int used() {
        return used;
    }

    public int freeRangeCount() {
        return freeCount;
    }

    /**
     * Reserves {@code count} vertices. Returns the start vertex, or -1 when no
     * single free range is large enough.
     */
    public int allocate(int count) {
        if (count <= 0) {
            return -1;
        }
        for (int i = 0; i < freeCount; i++) {
            if (freeLength[i] < count) {
                continue;
            }
            int start = freeStart[i];
            if (freeLength[i] == count) {
                removeAt(i);
            } else {
                freeStart[i] += count;
                freeLength[i] -= count;
            }
            used += count;
            return start;
        }
        return -1;
    }

    /** Returns a range and merges it with free neighbours. */
    public void release(int start, int count) {
        if (count <= 0 || start < 0 || count > capacity - start) {
            return;
        }
        used = Math.max(0, used - count);
        insertFree(start, count);
    }

    /** Adds new space at the end of the arena after the GPU buffer grows. */
    public void growTo(int newCapacity) {
        if (newCapacity <= capacity) {
            return;
        }
        int oldCapacity = capacity;
        capacity = newCapacity;
        insertFree(oldCapacity, newCapacity - oldCapacity);
    }

    private void insertFree(int start, int length) {
        if (length <= 0) {
            return;
        }
        int index = 0;
        while (index < freeCount && freeStart[index] < start) {
            index++;
        }
        if (index > 0) {
            int previous = index - 1;
            if (freeStart[previous] + freeLength[previous] == start) {
                freeLength[previous] += length;
                if (index < freeCount && freeStart[index] == start + length) {
                    freeLength[previous] += freeLength[index];
                    removeAt(index);
                }
                return;
            }
        }
        if (index < freeCount && start + length == freeStart[index]) {
            freeStart[index] = start;
            freeLength[index] += length;
            return;
        }
        ensureFreeCapacity(freeCount + 1);
        System.arraycopy(freeStart, index, freeStart, index + 1, freeCount - index);
        System.arraycopy(freeLength, index, freeLength, index + 1, freeCount - index);
        freeStart[index] = start;
        freeLength[index] = length;
        freeCount++;
    }

    private void removeAt(int index) {
        int moved = freeCount - index - 1;
        if (moved > 0) {
            System.arraycopy(freeStart, index + 1, freeStart, index, moved);
            System.arraycopy(freeLength, index + 1, freeLength, index, moved);
        }
        freeCount--;
    }

    private void ensureFreeCapacity(int needed) {
        if (needed <= freeStart.length) {
            return;
        }
        int capacity = Math.max(needed, freeStart.length * 2);
        int[] starts = new int[capacity];
        int[] lengths = new int[capacity];
        System.arraycopy(freeStart, 0, starts, 0, freeCount);
        System.arraycopy(freeLength, 0, lengths, 0, freeCount);
        freeStart = starts;
        freeLength = lengths;
    }
}
