package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Per-boat, region-owned. Remembers a successful dry ON_LAND result, never a
 * chunk, world, entity list or passenger. Check all overlapping section tokens
 * before using it, including the one-block fringe of the friction test.
 */
public final class StationaryBoatGround {
    private final Object[] tokens = new Object[8]; // at most 2 x 2 x 2 sections
    private AABB bounds;
    private int minChunkX, maxChunkX, minChunkZ, maxChunkZ, firstSection, lastSection;
    private int minBuildY, maxBuildY;
    private float friction;

    public float friction() {
        return this.friction;
    }

    public boolean matches(ServerLevel level, AABB box) {
        if (this.bounds == null || !this.bounds.equals(box) || level.getMinY() != minBuildY || level.getMaxY() != maxBuildY) return false;
        int i = 0;
        for (int cx = minChunkX; cx <= maxChunkX; ++cx) {
            for (int cz = minChunkZ; cz <= maxChunkZ; ++cz) {
                if (!TickThread.isTickThreadFor(level, cx, cz)) return false;
                LevelChunk chunk = level.getChunkIfLoaded(cx, cz);
                if (chunk == null) return false;
                for (int sy = firstSection; sy <= lastSection; ++sy) {
                    if (chunk.getSection(sy).getStates().lophine$boatToken() != tokens[i++]) return false;
                }
            }
        }
        return true;
    }

    /** The caller validates dryness and static shapes in the original friction loop. Only read section tokens here. */
    public void capture(ServerLevel level, AABB box, float landFriction, boolean reusable) {
        this.bounds = null;
        if (!(landFriction > 0.0F) || box.getXsize() > 3.0 || box.getYsize() > 3.0 || box.getZsize() > 3.0) return;
        int x0 = Mth.floor(box.minX) - 1, x1 = Mth.ceil(box.maxX);
        int z0 = Mth.floor(box.minZ) - 1, z1 = Mth.ceil(box.maxZ);
        int y0 = Mth.floor(box.minY - 0.001) - 1, groundMax = Mth.ceil(box.minY);
        int y1 = Math.max(groundMax, Mth.ceil(box.maxY + 0.001) - 1);
        if (!level.isInValidBounds(new BlockPos(x0, y0, z0)) || !level.isInValidBounds(new BlockPos(x1, y1, z1))) return;
        minChunkX = x0 >> 4;
        maxChunkX = x1 >> 4;
        minChunkZ = z0 >> 4;
        maxChunkZ = z1 >> 4;
        firstSection = level.getSectionIndex(y0);
        lastSection = level.getSectionIndex(y1);
        minBuildY = level.getMinY();
        maxBuildY = level.getMaxY();
        int i = 0;
        for (int cx = minChunkX; cx <= maxChunkX; ++cx) {
            for (int cz = minChunkZ; cz <= maxChunkZ; ++cz) {
                if (!TickThread.isTickThreadFor(level, cx, cz)) return;
                LevelChunk chunk = level.getChunkIfLoaded(cx, cz);
                if (chunk == null) return;
                for (int sy = firstSection; sy <= lastSection; ++sy) {
                    tokens[i++] = chunk.getSection(sy).getStates().lophine$boatToken();
                }
            }
        }
        // A negative result still watches the sections so dynamic blocks don't cause a rescan every tick.
        this.friction = reusable ? landFriction : Float.NaN;
        this.bounds = box;
    }

    /** Only an exact flush contact with an ordinary support can prove that a gravity step is zero. */
    public static boolean blocksGravity(BlockState state, BlockPos pos, AABB box, Vec3 movement) {
        if (movement.x != 0.0 || movement.z != 0.0 || !(movement.y >= -0.05 && movement.y < -CollisionUtil.COLLISION_EPSILON)) {
            return false;
        }
        Block block = state.getBlock();
        // Slabs, trapdoors and pillars use a fixed collision box for each state.
        // Waterlogging changes the fluid but not the solid top face. Fluid updates
        // and both entityInside passes are still performed by the boat.
        boolean slab = block.getClass() == SlabBlock.class;
        boolean trapdoor = block.getClass() == net.minecraft.world.level.block.TrapDoorBlock.class;
        if (block.getClass() != Block.class && !slab && !trapdoor && block != Blocks.SOUL_SAND
                && block.getClass() != net.minecraft.world.level.block.RotatedPillarBlock.class) return false;
        if (!state.moonrise$hasCache() || (!slab && !trapdoor && !state.getFluidState().isEmpty())) return false;
        var collision = state.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, pos);
        if (collision.isEmpty()) return false;
        // A slab and soul sand have a single rectangular collision volume even when
        // the discrete shape has multiple cells and Moonrise has no single-AABB hint.
        AABB shape = slab || trapdoor || block == Blocks.SOUL_SAND
                ? collision.bounds() : collision.moonrise$getSingleAABBRepresentation();
        return shape != null && shape.maxY + pos.getY() == box.minY
                && CollisionUtil.collideY(shape.move(pos), box, movement.y) == 0.0;
    }
}
