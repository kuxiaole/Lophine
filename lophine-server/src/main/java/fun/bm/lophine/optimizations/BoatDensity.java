package fun.bm.lophine.optimizations;

import java.util.function.IntBinaryOperator;

/** Owned by one ChunkEntitySlices. Counts survive config reloads and disappear with the slice. */
public final class BoatDensity {
    private int boats;
    private long lastCheck = Long.MIN_VALUE;
    private boolean dense;

    public void addBoat() {
        ++this.boats;
    }

    public void removeBoat() {
        --this.boats;
    }

    int count() {
        return this.boats;
    }

    boolean isDense() {
        return this.dense;
    }

    boolean needsCheck(long now, int interval) {
        return this.lastCheck == Long.MIN_VALUE || now < this.lastCheck || now - this.lastCheck >= Math.max(1, interval);
    }

    int sample(long now, int chunkX, int chunkZ, IntBinaryOperator countAt, int activateAt, int deactivateAt) {
        int total = this.boats;
        for (int dx = -1; dx <= 1; ++dx) {
            for (int dz = -1; dz <= 1; ++dz) {
                if (dx != 0 || dz != 0) {
                    total += countAt.applyAsInt(chunkX + dx, chunkZ + dz);
                }
            }
        }

        int enter = Math.max(1, activateAt);
        int exit = Math.clamp(deactivateAt, 0, enter - 1);
        this.dense = this.dense ? total > exit : total >= enter;
        this.lastCheck = now;
        return total;
    }
}
