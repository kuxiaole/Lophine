package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.util.TickThread;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/** One zero-length segment. Never reused across passes or ticks. */
public final class StationaryBoatSweep {
    private Level checkedLevel;
    private int checkedX, checkedZ;

    public boolean owns(Level level, BlockPos pos) {
        int x = pos.getX() >> 4, z = pos.getZ() >> 4;
        // A radius of exactly 16 blocks gives the same [chunk-1, chunk+1] square
        // for every position in the column. A change of world/column needs a new check.
        if (level == checkedLevel && x == checkedX && z == checkedZ) return true;
        if (!TickThread.isTickThreadFor(level, pos, 16)) return false;
        checkedLevel = level;
        checkedX = x;
        checkedZ = z;
        return true;
    }

    public static boolean visit(AABB box, BlockGetter.BlockStepVisitor visitor) {
        // BlockPos.betweenClosed order and inclusive endpoints, without iterator divisions.
        int x0 = Mth.floor(box.minX), y0 = Mth.floor(box.minY), z0 = Mth.floor(box.minZ);
        int x1 = Mth.floor(box.maxX), y1 = Mth.floor(box.maxY), z1 = Mth.floor(box.maxZ);
        var cursor = new BlockPos.MutableBlockPos();
        for (int z = z0; ; z++) {
            for (int y = y0; ; y++) {
                for (int x = x0; ; x++) {
                    if (!visitor.visit(cursor.set(x, y, z), 0)) return false;
                    if (x == x1) break;
                }
                if (y == y1) break;
            }
            if (z == z1) break;
        }
        return true;
    }

    // Same arithmetic as AABB.collidedAlongVector with a zero vector. A zero-length
    // ray cannot cross a face. Keep the half-open upper bound and the 1e-7 margin.
    public static boolean intersects(AABB hull, AABB part) {
        return axis(hull.minX, hull.maxX, part.minX, part.maxX)
            && axis(hull.minY, hull.maxY, part.minY, part.maxY)
            && axis(hull.minZ, hull.maxZ, part.minZ, part.maxZ);
    }

    private static boolean axis(double min, double max, double low, double high) {
        double center = Mth.lerp(0.5, min, max);
        double extent = (max - min) * 0.5 - 1.0E-7;
        return center >= low - extent && center < high + extent;
    }

    public static boolean intersects(AABB hull, VoxelShape shape, BlockPos pos) {
        if (shape.isEmpty()) return false;
        AABB single = shape.moonrise$getSingleAABBRepresentation();
        if (shape.moonrise$offsetX() == 0.0 && shape.moonrise$offsetY() == 0.0 && shape.moonrise$offsetZ() == 0.0) {
            if (single != null) return intersectsAt(hull, single, pos);
            // Slabs can use multi-cell shapes without a single-AABB hint. Translate
            // each cached part in the comparison, without moving the entire shape.
            var parts = shape.toAabbs();
            for (int i = 0, size = parts.size(); i < size; ++i) {
                if (intersectsAt(hull, parts.get(i), pos)) return true;
            }
            return false;
        }
        // With an existing offset the order of additions affects rounding.
        for (AABB part : shape.move(pos).toAabbs()) {
            if (intersects(hull, part)) return true;
        }
        return false;
    }

    private static boolean intersectsAt(AABB hull, AABB part, BlockPos pos) {
        return axis(hull.minX, hull.maxX, part.minX + pos.getX(), part.maxX + pos.getX())
            && axis(hull.minY, hull.maxY, part.minY + pos.getY(), part.maxY + pos.getY())
            && axis(hull.minZ, hull.maxZ, part.minZ + pos.getZ(), part.maxZ + pos.getZ());
    }
}
