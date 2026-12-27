package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import fun.bm.lophine.LophineLogger;
import fun.bm.lophine.config.modules.optimizations.DenseBoatsConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class DenseBoatOptimizations {
    private DenseBoatOptimizations() {}

    public static boolean optimizeFriction(Level level, BlockPos pos) {
        return DenseBoatsConfig.groundFriction && isDense(level, pos);
    }

    public static boolean canReuseSpawnCandidate(ServerLevel level, BlockPos pos) {
        // A listener can change the block or biome between selection and validation.
        return DenseBoatsConfig.spawnCandidates && isDense(level, pos)
                && PreCreatureSpawnEvent.getHandlerList().getRegisteredListeners().length == 0;
    }

    private static boolean isDense(Level level, BlockPos pos) {
        if (!DenseBoatsConfig.enabled || !(level instanceof ServerLevel)) {
            return false;
        }
        int chunkX = pos.getX() >> 4;
        int chunkZ = pos.getZ() >> 4;
        BoatDensity density = getDensity(level, chunkX, chunkZ);
        if (density == null) {
            return false;
        }
        long now = level.getGameTime();
        if (density.needsCheck(now, DenseBoatsConfig.checkIntervalTicks)) {
            boolean wasDense = density.isDense();
            int total = density.sample(now, chunkX, chunkZ, (x, z) -> {
                BoatDensity neighbour = getDensity(level, x, z);
                return neighbour == null ? 0 : neighbour.count();
            }, DenseBoatsConfig.activateAt, DenseBoatsConfig.deactivateAt);
            if (DenseBoatsConfig.logTransitions && wasDense != density.isDense()) {
                LophineLogger.LOGGER.info("Dense boat optimizations {} in {} chunk [{}, {}] ({} boats in 3x3 chunks)",
                        density.isDense() ? "enabled" : "disabled", level.dimension(), chunkX, chunkZ, total);
            }
        }
        return density.isDense();
    }

    private static BoatDensity getDensity(Level level, int chunkX, int chunkZ) {
        if (!TickThread.isTickThreadFor(level, chunkX, chunkZ)) {
            return null;
        }
        // Never create slices or request chunk loads. All mutable state stays on the owning region.
        ChunkEntitySlices slices = level.moonrise$getEntityLookup().getChunk(chunkX, chunkZ);
        return slices != null && slices.status.isOrAfter(FullChunkStatus.FULL) ? slices.lophine$boatDensity : null;
    }

    public static boolean intersectsGround(VoxelShape shape, BlockPos pos, AABB box) {
        if (shape.isEmpty()) {
            return false;
        }
        // The non-empty 0.001-high boat footprint is a single AABB. Use the same AND tests as Moonrise.
        AABB single = shape.moonrise$getSingleAABBRepresentation();
        if (single == null) {
            return CollisionUtil.voxelShapeIntersectNoEmpty(shape.move(pos), box);
        }
        if (shape.moonrise$offsetX() != 0 || shape.moonrise$offsetY() != 0 || shape.moonrise$offsetZ() != 0) {
            // Keep the exact order of floating-point additions for already translated shapes.
            return CollisionUtil.voxelShapeIntersect(shape.move(pos).bounds(), box);
        }
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        return CollisionUtil.voxelShapeIntersect(box, single.minX + x, single.minY + y, single.minZ + z,
                single.maxX + x, single.maxY + y, single.maxZ + z);
    }
}
