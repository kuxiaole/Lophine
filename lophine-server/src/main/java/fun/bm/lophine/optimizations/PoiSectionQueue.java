package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.level.poi.PoiChunk;
import fun.bm.lophine.config.modules.optimizations.IronFarmConfig;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/** Scratch space for a single breadth-first search. Only primitive data survives between calls. */
public final class PoiSectionQueue {
    private static final int LIMIT = 4096;
    // A 128-block overworld search spans 17 x 17 chunks and 24 sections (6,936 entries).
    private static final int PORTAL_LIMIT = 8192;
    private static final ThreadLocal<PoiSectionQueue> SPARE = new ThreadLocal<>();
    private long[] queue = new long[0];
    private long[] seen = new long[0];
    private int read, write;
    private int centerX, centerY, centerZ;
    // Only owned, already loaded columns during a single uninterrupted portal scan.
    private PoiChunk[] columns = new PoiChunk[0];
    private boolean hasColumns;
    private int minX, minY, minZ, maxX, maxY, maxZ, height, plane;

    private PoiSectionQueue() {}

    public static @Nullable PoiSectionQueue borrow(int x, int y, int z, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (!IronFarmConfig.enabled || !IronFarmConfig.compactPoiSearch) return null;
        return borrowBounded(x, y, z, minX, minY, minZ, maxX, maxY, maxZ, LIMIT);
    }

    public static @Nullable PoiSectionQueue borrowPortal(int x, int y, int z, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return borrowBounded(x, y, z, minX, minY, minZ, maxX, maxY, maxZ, PORTAL_LIMIT);
    }

    private static @Nullable PoiSectionQueue borrowBounded(int x, int y, int z, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, int limit) {
        if (x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ
                || minX <= -(1 << 21) || maxX >= (1 << 21) - 1 || minZ <= -(1 << 21) || maxZ >= (1 << 21) - 1
                || minY <= -(1 << 19) || maxY >= (1 << 19) - 1) return null;
        long plane = (long)(maxX - minX + 1) * (maxY - minY + 1);
        if (plane > limit || plane * (maxZ - minZ + 1) > limit) return null;
        int volume = (int)plane * (maxZ - minZ + 1);
        PoiSectionQueue q = SPARE.get();
        // Detach before callbacks. A nested search gets its own storage. Exceptions just discard the loan.
        if (q == null) q = new PoiSectionQueue();
        else SPARE.set(null);
        q.centerX = x;
        q.centerY = y;
        q.centerZ = z;
        q.minX = minX;
        q.minY = minY;
        q.minZ = minZ;
        q.maxX = maxX;
        q.maxY = maxY;
        q.maxZ = maxZ;
        q.height = maxY - minY + 1;
        q.plane = (int)plane;
        q.read = q.write = 0;
        int words = (volume + 63) >>> 6;
        if (q.queue.length < volume) {
            q.queue = new long[volume];
            q.seen = new long[words];
        } else {
            Arrays.fill(q.seen, 0, words, 0L);
        }
        q.add(q.index(x, y, z), x, y, z);
        return q;
    }

    private int index(int x, int y, int z) {
        return (z - minZ) * plane + (x - minX) * height + y - minY;
    }

    private void add(int index, int x, int y, int z) {
        int word = index >>> 6;
        long bit = 1L << (index & 63);
        long bits = seen[word];
        if ((bits & bit) == 0L) {
            seen[word] = bits | bit;
            queue[write++] = CoordinateUtils.getChunkSectionKey(x, y, z);
        }
    }

    public boolean hasNext() {
        return read < write;
    }

    public long next() {
        return queue[read++];
    }

    public void expand(int x, int y, int z) {
        // Same order as Moonrise's nested dz, dx, dy loops. Outside sections would be discarded on dequeue.
        int i = index(x, y, z);
        if (z > minZ) add(i - plane, x, y, z - 1);
        if (x > minX) add(i - height, x - 1, y, z);
        if (y > minY) add(i - 1, x, y - 1, z);
        if (y < maxY) add(i + 1, x, y + 1, z);
        if (x < maxX) add(i + height, x + 1, y, z);
        if (z < maxZ) add(i + plane, x, y, z + 1);
    }

    /**
     * First discovery in the six-neighbour BFS follows the lexicographically first
     * shortest path: -z, -x, -y, +y, +x, +z. Emit only children whose next step
     * continues that order. Each has exactly one parent. Clipping or distance
     * pruning cannot remove that parent while leaving the child reachable: every
     * shortest path stays inside the bounds and is monotone in box distance.
     * Only used for portal searches, whose distance bound never increases.
     */
    public void expandPortal(int x, int y, int z) {
        if (z <= centerZ) {
            if (x <= centerX) {
                if (y == centerY) {
                    if (x == centerX && z > minZ) queue[write++] = CoordinateUtils.getChunkSectionKey(x, y, z - 1);
                    if (x > minX) queue[write++] = CoordinateUtils.getChunkSectionKey(x - 1, y, z);
                }
                if (y <= centerY && y > minY) queue[write++] = CoordinateUtils.getChunkSectionKey(x, y - 1, z);
                if (y >= centerY && y < maxY) queue[write++] = CoordinateUtils.getChunkSectionKey(x, y + 1, z);
            }
            if (x >= centerX && x < maxX) queue[write++] = CoordinateUtils.getChunkSectionKey(x + 1, y, z);
        }
        if (z >= centerZ && z < maxZ) queue[write++] = CoordinateUtils.getChunkSectionKey(x, y, z + 1);
    }

    public @Nullable PoiChunk loadedColumn(int x, int z) {
        int width = maxX - minX + 1;
        int count = width * (maxZ - minZ + 1);
        if (columns.length < count) columns = new PoiChunk[count];
        return columns[(z - minZ) * width + (x - minX)];
    }

    public void rememberColumn(int x, int z, PoiChunk column) {
        columns[(z - minZ) * (maxX - minX + 1) + (x - minX)] = column;
        hasColumns = true;
    }

    public void forgetColumns() {
        if (hasColumns) {
            Arrays.fill(columns, null);
            hasColumns = false;
        }
    }

    public void recycle() {
        forgetColumns();
        SPARE.set(this);
    }
}
