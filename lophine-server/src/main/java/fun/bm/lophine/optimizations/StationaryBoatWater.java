package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityFluidInteraction;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.InsideBlockEffectType;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.entity.vehicle.boat.ChestBoat;
import net.minecraft.world.entity.vehicle.boat.ChestRaft;
import net.minecraft.world.entity.vehicle.boat.Raft;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SoulSandBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * One boat, one immutable hull. Every use checks ownership and all affected
 * palettes, even between the two effect passes. No world, chunk, entity, fluid
 * tag membership, collision result for a dynamic block or tick deadline is retained.
 */
public final class StationaryBoatWater {
    private final Object[] tokens = new Object[8];
    private final FluidState[] states = new FluidState[18]; // 3 x 2 x 3 at most
    private final float[] heights = new float[18];
    private final Vec3[] currents = new Vec3[18];
    private AABB hull;
    private int x0, y0, z0, x1, y1, z1;
    private boolean valid, waterOnly, passive;
    private boolean touchesWater;
    private BlockPos lastContact;

    public static boolean supports(Class<?> type) {
        // All four inherit Entity.onInsideBlock. A zero-length shape clip cannot reset fall distance.
        return type == Boat.class || type == Raft.class || type == ChestBoat.class || type == ChestRaft.class;
    }

    public boolean prepare(ServerLevel level, AABB box) {
        if (level.getCurrentWorldData().captureTreeGeneration) return false;
        if (!box.equals(hull)) {
            valid = false;
            if (!(box.getXsize() > 0 && box.getXsize() <= 2 && box.getZsize() > 0 && box.getZsize() <= 2
                    && box.getYsize() > 0.001 && box.getYsize() < 0.999)) return false;
            int minX = Mth.floor(box.minX), minY = Mth.floor(box.minY), minZ = Mth.floor(box.minZ);
            int maxX = Mth.ceil(box.maxX) - 1, maxY = Mth.ceil(box.maxY + 0.001) - 1, maxZ = Mth.ceil(box.maxZ) - 1;
            if (maxX - minX > 2 || maxY - minY > 1 || maxZ - minZ > 2
                    || !level.isInValidBounds(new BlockPos(minX - 1, minY - 1, minZ - 1))
                    || !level.isInValidBounds(new BlockPos(maxX + 1, maxY + 1, maxZ + 1))) return false;
            x0 = minX; y0 = minY; z0 = minZ;
            x1 = maxX; y1 = maxY; z1 = maxZ;
            hull = box;
        }

        // Same ownership envelope as checkInsideBlocks (16 blocks around each
        // visited position). Never force a load on a missing or foreign chunk.
        if (!TickThread.isTickThreadFor(level, (x0 >> 4) - 1, (z0 >> 4) - 1, (x1 >> 4) + 1, (z1 >> 4) + 1)) return false;
        int first = level.getSectionIndex(y0 - 1), last = level.getSectionIndex(y1 + 1);
        int index = 0;
        for (int cx = (x0 - 1) >> 4; cx <= (x1 + 1) >> 4; ++cx) {
            for (int cz = (z0 - 1) >> 4; cz <= (z1 + 1) >> 4; ++cz) {
                LevelChunk chunk = level.getChunkIfLoaded(cx, cz);
                if (chunk == null || first < 0 || last >= chunk.getSections().length) return false;
                for (int sy = first; sy <= last; ++sy) {
                    Object token = chunk.getSection(sy).getStates().lophine$boatToken();
                    if (tokens[index] != token) {
                        valid = false;
                        tokens[index] = token;
                    }
                    ++index;
                }
            }
        }
        if (!valid) {
            waterOnly = capture(level);
            valid = true;
        }
        return waterOnly;
    }

    private boolean capture(BlockGetter level) {
        Arrays.fill(currents, null);
        passive = true;
        touchesWater = false;
        lastContact = null;
        AABB contactBox = hull.deflate(1.0E-5F);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int z = z0; z <= z1; ++z) {
            for (int y = y0; y <= y1; ++y) {
                for (int x = x0; x <= x1; ++x) {
                    cursor.set(x, y, z);
                    BlockState state = level.getBlockState(cursor);
                    FluidState fluid = state.getFluidState();
                    if (!fluid.isEmpty() && fluid.getType() != Fluids.WATER) return false;
                    int i = index(cursor);
                    states[i] = fluid;
                    heights[i] = fluid.isEmpty() ? 0 : fluid.getHeight(level, cursor);
                    // StationaryBoatSweep.visit uses inclusive floor endpoints in z/y/x order.
                    if (!passive || state.isAir() || x < Mth.floor(contactBox.minX) || x > Mth.floor(contactBox.maxX)
                            || y < Mth.floor(contactBox.minY) || y > Mth.floor(contactBox.maxY)
                            || z < Mth.floor(contactBox.minZ) || z > Mth.floor(contactBox.maxZ)) continue;
                    if (!passiveBlock(state.getBlock())) {
                        passive = false;
                        continue;
                    }
                    lastContact = cursor.immutable();
                    // Fluid.getAABB adds y to the height as floats, including at negative heights.
                    if (!fluid.isEmpty() && StationaryBoatSweep.intersects(hull,
                            new AABB(x, y, z, x + 1.0, y + heights[i], z + 1.0))) {
                        touchesWater = true;
                    }
                }
            }
        }
        return true;
    }

    private static boolean passiveBlock(Block block) {
        // Exact classes only. Their entity-inside shape is Shapes.block() and
        // their entityInside is empty. Portals, bubbles, fire and custom blocks
        // force the entire original sweep in its original order.
        Class<?> type = block.getClass();
        return type == Block.class || type == SlabBlock.class || type == TrapDoorBlock.class
            || type == RotatedPillarBlock.class || type == LiquidBlock.class || type == VineBlock.class
            || type == ChainBlock.class || type == LadderBlock.class || type == WallSignBlock.class || type == SoulSandBlock.class;
    }

    public boolean collect(InsideBlockEffectApplier.StepBasedCollector collector, EntityFluidInteraction interaction) {
        if (!valid || !waterOnly || !passive) return false;
        // In 26.4.1 source and flowing water share one tracker. Preserve the
        // movement flag for fall damage and the single step-zero effect per pass.
        if (lastContact != null) collector.advanceStep(0, lastContact);
        if (touchesWater) {
            interaction.visitedFluidDuringMovement(Fluids.WATER);
            collector.apply(InsideBlockEffectType.EXTINGUISH);
        }
        return true;
    }

    public boolean contains(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return minX >= x0 && minY >= y0 && minZ >= z0 && maxX <= x1 && maxY <= y1 && maxZ <= z1;
    }

    private int index(BlockPos p) {
        return (p.getY() - y0) * 9 + (p.getZ() - z0) * 3 + p.getX() - x0;
    }

    public FluidState state(BlockPos p) {
        return states[index(p)];
    }

    public float height(BlockPos p) {
        return heights[index(p)];
    }

    public Vec3 flow(BlockGetter level, BlockPos pos) {
        int i = index(pos);
        Vec3 current = currents[i];
        if (current != null) return current;
        FluidState state = states[i];
        current = state.getFlow(level, pos);
        // Non-falling water only reads adjacent fluid, blocksMotion and below.
        // Falling water can query a context-dependent sturdy face. Keep it live.
        if (!state.isFalling()) currents[i] = current;
        return current;
    }
}
