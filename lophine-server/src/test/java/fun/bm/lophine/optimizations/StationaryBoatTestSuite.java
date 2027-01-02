package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.util.TickThread;
import fun.bm.lophine.config.modules.optimizations.DenseBoatsConfig;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StationaryBoatTestSuite {
    private static final AABB BOX = new AABB(3.3125, 64, 3.3125, 4.6875, 64.5625, 4.6875);

    @BeforeAll
    static void bootstrap() {
        org.bukkit.support.RegistryHelper.setup(net.minecraft.world.flag.FeatureFlags.VANILLA_SET);
    }

    private static LevelChunkSection section() {
        var palette = new PalettedContainer<>(Blocks.AIR.defaultBlockState(), Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), null);
        return new LevelChunkSection(palette, null);
    }

    private static ServerLevel level() {
        var level = mock(ServerLevel.class);
        when(level.isInValidBounds(any())).thenReturn(true);
        when(level.getSectionIndex(anyInt())).thenAnswer(inv -> ((int)inv.getArgument(0) >> 4) + 4);
        when(level.getCurrentWorldData()).thenReturn(mock(RegionizedWorldData.class));
        return level;
    }

    private static LevelChunk chunk(ServerLevel level, int cx, int cz) {
        var chunk = mock(LevelChunk.class);
        when(level.getChunkIfLoaded(cx, cz)).thenReturn(chunk);
        var a = section();
        var b = section();
        when(chunk.getSection(7)).thenReturn(a);
        when(chunk.getSection(8)).thenReturn(b);
        when(chunk.getBlockStateFinal(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
            int x = inv.getArgument(0), y = inv.getArgument(1), z = inv.getArgument(2);
            return (y < 64 ? a : b).getBlockState(x & 15, y & 15, z & 15);
        });
        return chunk;
    }

    @Test
    void normalWritesBulkWritesPaletteMutationAndSectionReplacementInvalidate() {
        var level = level();
        var chunk = chunk(level, 0, 0);
        var cache = new StationaryBoatGround();
        try (var threads = mockStatic(TickThread.class)) {
            threads.when(() -> TickThread.isTickThreadFor(level, 0, 0)).thenReturn(true);
            LevelChunkSection ground = chunk.getSection(7);
            ground.setBlockState(4, 15, 4, Blocks.STONE.defaultBlockState());
            cache.capture(level, BOX, 0.6F, true);
            assertTrue(cache.matches(level, BOX));
            assertEquals(0.6F, cache.friction());
            assertFalse(cache.matches(level, BOX.move(0.001, 0, 0)));
            ground.setBlockState(4, 15, 4, Blocks.BLUE_ICE.defaultBlockState(), false);
            assertFalse(cache.matches(level, BOX));
            cache.capture(level, BOX, 0.989F, true);
            assertTrue(cache.matches(level, BOX));
            ground.getStates().set(4, 15, 4, Blocks.AIR.defaultBlockState());
            assertFalse(cache.matches(level, BOX));
            cache.capture(level, BOX, 0.6F, true);
            ground.recalcBlockCounts();
            assertFalse(cache.matches(level, BOX));
            cache.capture(level, BOX, 0.6F, true);
            var replacement = section();
            when(chunk.getSection(7)).thenReturn(replacement);
            assertFalse(cache.matches(level, BOX));
        }
    }

    @Test
    void watchesEightSectionsAtNegativeBoundaryAndRefusesForeignOrUnloadedChunks() {
        var level = level();
        var edge = BOX.move(-4, 0, -4);
        var cache = new StationaryBoatGround();
        try (var threads = mockStatic(TickThread.class)) {
            for (int cx = -1; cx <= 0; ++cx) {
                for (int cz = -1; cz <= 0; ++cz) {
                    int x = cx, z = cz;
                    chunk(level, x, z);
                    threads.when(() -> TickThread.isTickThreadFor(level, x, z)).thenReturn(true);
                }
            }
            cache.capture(level, edge, 0.6F, true);
            assertTrue(cache.matches(level, edge));
            for (int x = -1; x <= 0; ++x) {
                for (int z = -1; z <= 0; ++z) {
                    for (int s = 7; s <= 8; ++s) {
                        level.getChunkIfLoaded(x, z).getSection(s).getStates().set(0, 0, 0, Blocks.STONE.defaultBlockState());
                        assertFalse(cache.matches(level, edge));
                        cache.capture(level, edge, 0.6F, true);
                    }
                }
            }
            threads.when(() -> TickThread.isTickThreadFor(level, -1, -1)).thenReturn(false);
            clearInvocations(level);
            assertFalse(cache.matches(level, edge));
            verify(level, never()).getChunkIfLoaded(-1, -1);
            threads.when(() -> TickThread.isTickThreadFor(level, -1, -1)).thenReturn(true);
            when(level.getChunkIfLoaded(0, 0)).thenReturn(null);
            assertFalse(cache.matches(level, edge));
            cache.capture(level, edge, 0.6F, true);
            assertFalse(cache.matches(level, edge));
        }
    }

    @Test
    void wetHullDynamicShapeAndUnvisitedTopLayerNeverProduceAHit() throws Exception {
        var level = level();
        var chunk = chunk(level, 0, 0);
        var pos = new BlockPos(4, 64, 4);
        chunk.getSection(7).setBlockState(4, 15, 4, Blocks.STONE.defaultBlockState());
        var boat = stationaryBoat(level, chunk, pos);
        var tick = AbstractBoat.class.getDeclaredMethod("lophine$statusForTick");
        tick.setAccessible(true);
        var hit = AbstractBoat.class.getDeclaredField("lophine$checkSupport");
        hit.setAccessible(true);
        boolean before = DenseBoatsConfig.stationaryGround;
        try (var threads = mockStatic(TickThread.class); var dense = mockStatic(DenseBoatOptimizations.class, CALLS_REAL_METHODS)) {
            threads.when(() -> TickThread.isTickThreadFor(level, 0, 0)).thenReturn(true);
            dense.when(() -> DenseBoatOptimizations.optimizeFriction(level, pos)).thenReturn(true);
            DenseBoatsConfig.stationaryGround = true;
            // Lava has a fluid state but does not change vanilla boat status to IN_WATER.
            for (var block : new Block[] {Blocks.LAVA, Blocks.MOVING_PISTON, Blocks.NETHER_PORTAL}) {
                chunk.getSection(8).setBlockState(4, 0, 4, block.defaultBlockState());
                assertEquals(AbstractBoat.Status.ON_LAND, tick.invoke(boat));
                assertFalse(hit.getBoolean(boat));
                assertEquals(AbstractBoat.Status.ON_LAND, tick.invoke(boat));
                assertEquals(block == Blocks.NETHER_PORTAL, hit.getBoolean(boat));
            }
            // A taller hull extends beyond the ground scan. Do not assume that the rest is dry.
            when(boat.getBoundingBox()).thenReturn(BOX.expandTowards(0, 1, 0));
            assertEquals(AbstractBoat.Status.ON_LAND, tick.invoke(boat));
            assertEquals(AbstractBoat.Status.ON_LAND, tick.invoke(boat));
            assertFalse(hit.getBoolean(boat));
        } finally {
            DenseBoatsConfig.stationaryGround = before;
        }
    }

    @Test
    void gravityRequiresLiveExactOrdinarySupportAndNoHorizontalMovement() {
        BlockPos ground = new BlockPos(4, 63, 4);
        Vec3 fall = new Vec3(0, -0.04, 0);
        BlockState stone = Blocks.STONE.defaultBlockState();
        assertTrue(StationaryBoatGround.blocksGravity(stone, ground, BOX, fall));
        assertTrue(StationaryBoatGround.blocksGravity(Blocks.STONE_SLAB.defaultBlockState(), ground, BOX.move(0, -0.5, 0), fall));
        assertTrue(StationaryBoatGround.blocksGravity(Blocks.SOUL_SAND.defaultBlockState(), ground, BOX.move(0, -0.125, 0), fall));
        var wet = Blocks.STONE_SLAB.defaultBlockState().setValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED, true);
        assertTrue(StationaryBoatGround.blocksGravity(wet, ground, BOX.move(0, -0.5, 0), fall));
        assertFalse(StationaryBoatGround.blocksGravity(wet, ground, BOX, fall));
        assertTrue(StationaryBoatGround.blocksGravity(Blocks.BAMBOO_BLOCK.defaultBlockState(), ground, BOX, fall));
        assertFalse(StationaryBoatGround.blocksGravity(Blocks.AIR.defaultBlockState(), ground, BOX, fall));
        assertFalse(StationaryBoatGround.blocksGravity(Blocks.SLIME_BLOCK.defaultBlockState(), ground, BOX, fall));
        assertFalse(StationaryBoatGround.blocksGravity(stone, ground, BOX.move(0, 0.000001, 0), fall));
        assertFalse(StationaryBoatGround.blocksGravity(stone, ground, BOX.move(3, 0, 0), fall));
        assertFalse(StationaryBoatGround.blocksGravity(stone, ground, BOX, fall.add(0.001, 0, 0)));
        assertFalse(StationaryBoatGround.blocksGravity(stone, ground, BOX, new Vec3(0, 0.04, 0)));
    }

    private static AbstractBoat stationaryBoat(ServerLevel level, LevelChunk chunk, BlockPos pos) {
        var boat = mock(AbstractBoat.class);
        boat.status = AbstractBoat.Status.ON_LAND;
        when(boat.getBoundingBox()).thenReturn(BOX);
        when(boat.level()).thenReturn(level);
        when(boat.blockPosition()).thenReturn(pos);
        when(boat.onGround()).thenReturn(true);
        when(boat.getDeltaMovement()).thenReturn(Vec3.ZERO);
        doAnswer(call -> {
            var p = (BlockPos)call.getArgument(0);
            return chunk.getBlockStateFinal(p.getX(), p.getY(), p.getZ());
        }).when(level).getBlockState(any(BlockPos.class));
        doAnswer(call -> level.getBlockState((BlockPos)call.getArgument(0)).getFluidState()).when(level).getFluidState(any(BlockPos.class));
        doCallRealMethod().when(boat).getGroundFriction();
        doCallRealMethod().when(boat).getStatus();
        return boat;
    }

    @Test
    void tickRechecksWaterImmediatelyAndReleasesOnBoardingOrDisable() throws Exception {
        ServerLevel level = level();
        var chunk = chunk(level, 0, 0);
        chunk.getSection(7).setBlockState(4, 15, 4, Blocks.STONE.defaultBlockState());
        var pos = new BlockPos(4, 64, 4);
        var boat = stationaryBoat(level, chunk, pos);
        var tickStatus = AbstractBoat.class.getDeclaredMethod("lophine$statusForTick");
        tickStatus.setAccessible(true);
        boolean before = DenseBoatsConfig.stationaryGround;
        try (var threads = mockStatic(TickThread.class); var dense = mockStatic(DenseBoatOptimizations.class, CALLS_REAL_METHODS)) {
            threads.when(() -> TickThread.isTickThreadFor(level, 0, 0)).thenReturn(true);
            dense.when(() -> DenseBoatOptimizations.optimizeFriction(level, pos)).thenReturn(true);
            DenseBoatsConfig.stationaryGround = true;
            assertEquals(AbstractBoat.Status.ON_LAND, tickStatus.invoke(boat));
            for (int i = 0; i < 25; ++i) assertEquals(AbstractBoat.Status.ON_LAND, tickStatus.invoke(boat));
            verify(boat, times(1)).getStatus();
            // Both water tests cover the same 2x2 layer. Read each fluid once,
            // then keep all 12 inner and 8 fringe friction reads.
            verify(level, times(4)).getFluidState(any(BlockPos.class));
            verify(chunk, times(24)).getBlockStateFinal(anyInt(), anyInt(), anyInt());
            chunk.getSection(8).setBlockState(4, 0, 4, Blocks.WATER.defaultBlockState());
            // A full source placed at the floor covers the 0.5625-high hull.
            assertEquals(AbstractBoat.Status.UNDER_WATER, tickStatus.invoke(boat));
            chunk.getSection(8).setBlockState(4, 0, 4, Blocks.AIR.defaultBlockState());
            assertEquals(AbstractBoat.Status.ON_LAND, tickStatus.invoke(boat));
            when(boat.isVehicle()).thenReturn(true);
            assertEquals(AbstractBoat.Status.ON_LAND, tickStatus.invoke(boat));
            when(boat.isVehicle()).thenReturn(false);
            DenseBoatsConfig.stationaryGround = false;
            assertEquals(AbstractBoat.Status.ON_LAND, tickStatus.invoke(boat));
            verify(boat, times(5)).getStatus();
            DenseBoatsConfig.stationaryGround = true;
            assertEquals(AbstractBoat.Status.ON_LAND, tickStatus.invoke(boat));
            when(boat.getDeltaMovement()).thenReturn(new Vec3(0.01, 0, 0));
            assertEquals(AbstractBoat.Status.ON_LAND, tickStatus.invoke(boat));
            verify(boat, times(7)).getStatus();
            when(boat.getDeltaMovement()).thenReturn(Vec3.ZERO);
            assertEquals(AbstractBoat.Status.ON_LAND, tickStatus.invoke(boat));
            chunk.getSection(7).setBlockState(4, 15, 4, Blocks.AIR.defaultBlockState());
            assertEquals(AbstractBoat.Status.IN_AIR, tickStatus.invoke(boat));
        } finally {
            DenseBoatsConfig.stationaryGround = before;
        }
    }
}
