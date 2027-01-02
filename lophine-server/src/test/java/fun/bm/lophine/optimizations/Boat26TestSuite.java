package fun.bm.lophine.optimizations;

import ca.spottedleaf.leafprofiler.LProfilerRegistry;
import ca.spottedleaf.leafprofiler.RegionizedProfiler;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.chunk.ChunkData;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import ca.spottedleaf.profiler.ProfileGraph;
import ca.spottedleaf.profiler.Profiler;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityFluidInteraction;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Boat26TestSuite {
    private static final AABB HULL = new AABB(3.3125, 64, 3.3125, 4.6875, 64.5625, 4.6875);
    private static final BlockPos P = new BlockPos(4, 64, 4);
    private static BlockState WATER;

    @BeforeAll
    static void bootstrap() {
        org.bukkit.support.RegistryHelper.setup(net.minecraft.world.flag.FeatureFlags.VANILLA_SET);
        WATER = Blocks.WATER.defaultBlockState();
    }

    private static class Grid implements AutoCloseable {
        final ServerLevel level = mock(ServerLevel.class);
        final RegionizedWorldData region = mock(RegionizedWorldData.class);
        final Map<Long, LevelChunk> chunks = new HashMap<>();
        final MockedStatic<TickThread> threads = mockStatic(TickThread.class);
        final StationaryBoatWater water = new StationaryBoatWater();
        final EntityFluidInteraction interaction = new EntityFluidInteraction();

        Grid() {
            when(level.getCurrentWorldData()).thenReturn(region);
            when(level.isInValidBounds(any())).thenReturn(true);
            when(level.getSectionIndex(anyInt())).thenAnswer(i -> ((int)i.getArgument(0) >> 4) + 4);
            when(level.getChunkIfLoaded(anyInt(), anyInt())).thenAnswer(i -> chunks.get(key(i.getArgument(0), i.getArgument(1))));
            when(level.getChunk(anyInt(), anyInt(), eq(ChunkStatus.FULL), eq(false)))
                .thenAnswer(i -> chunks.get(key(i.getArgument(0), i.getArgument(1))));
            when(level.getBlockState(any())).thenAnswer(i -> get(i.getArgument(0)));
            when(level.getFluidState(any())).thenAnswer(i -> get(i.getArgument(0)).getFluidState());
            threads.when(() -> TickThread.isTickThreadFor(eq(level), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(true);
            column(0, 0);
        }

        long key(int x, int z) { return ((long)x << 32) | (z & 0xffffffffL); }

        void column(int x, int z) {
            LevelChunk chunk = mock(LevelChunk.class);
            var sections = new LevelChunkSection[24];
            for (int i = 7; i <= 9; i++) {
                sections[i] = new LevelChunkSection(new PalettedContainer<>(Blocks.AIR.defaultBlockState(),
                    Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), null), null);
            }
            when(chunk.getSections()).thenReturn(sections);
            when(chunk.getSection(anyInt())).thenAnswer(i -> sections[(int)i.getArgument(0)]);
            when(chunk.getSectionIndexFromSectionY(anyInt())).thenAnswer(i -> (int)i.getArgument(0) + 4);
            when(chunk.getFluidState(any(BlockPos.class))).thenAnswer(i -> get(i.getArgument(0)).getFluidState());
            chunks.put(key(x,z), chunk);
        }

        LevelChunkSection section(BlockPos p) {
            return chunks.get(key(p.getX() >> 4, p.getZ() >> 4)).getSections()[(p.getY() >> 4) + 4];
        }

        void put(BlockPos p, BlockState state) {
            section(p).setBlockState(p.getX() & 15, p.getY() & 15, p.getZ() & 15, state);
        }

        BlockState get(BlockPos p) {
            return section(p).getBlockState(p.getX() & 15, p.getY() & 15, p.getZ() & 15);
        }

        @Override
        public void close() { threads.close(); }
    }

    @Test
    void twoPassesKeepWaterExtinguishOrderAndRereadBetweenEffects() {
        try (var g = new Grid()) {
            var effects = new InsideBlockEffectApplier.StepBasedCollector();
            var entity = mock(Entity.class);
            when(entity.isAlive()).thenReturn(true);
            g.put(P, WATER);
            g.put(P.west(), Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true));
            for (int i = 0; i < 2; ++i) {
                assertTrue(g.water.prepare(g.level, HULL));
                assertTrue(g.water.collect(effects, g.interaction));
                effects.applyAndClear(entity);
            }
            verify(entity, times(2)).clearFire();
            g.put(P, Blocks.AIR.defaultBlockState());
            g.put(P.west(), Blocks.STONE.defaultBlockState());
            assertTrue(g.water.prepare(g.level, HULL));
            assertTrue(g.water.collect(effects, g.interaction));
            effects.applyAndClear(entity);
            verify(entity, times(2)).clearFire();
            g.put(P, WATER);
            assertTrue(g.water.prepare(g.level, HULL));
            assertTrue(g.water.collect(effects, g.interaction));
            effects.applyAndClear(entity);
            g.put(P, Blocks.NETHER_PORTAL.defaultBlockState());
            assertTrue(g.water.prepare(g.level, HULL));
            assertFalse(g.water.collect(effects, g.interaction));
            verify(entity, times(3)).clearFire();
        }
    }

    @Test
    void cachedWaterPreservesMovementTrackerForFlowingAndSourceWater() {
        try (var g = new Grid()) {
            var effects = new InsideBlockEffectApplier.StepBasedCollector();
            var tracker = spy(new EntityFluidInteraction());
            var flowing = WATER.setValue(LiquidBlock.LEVEL, 2);
            g.put(P.west(), flowing);
            g.put(P, WATER);
            assertTrue(g.water.prepare(g.level, HULL));
            assertTrue(g.water.collect(effects, tracker));
            assertSame(WATER.getFluidState().getType(), flowing.getFluidState().getType());
            verify(tracker).visitedFluidDuringMovement(WATER.getFluidState().getType());
            var live = new EntityFluidInteraction();
            live.visitedFluidDuringMovement(flowing.getFluidState().getType());
            live.visitedFluidDuringMovement(WATER.getFluidState().getType());
            assertEquals(live.getFallDistanceMultiplier(), tracker.getFallDistanceMultiplier());
            assertEquals(0.0F, tracker.getFallDistanceMultiplier());
        }
    }

    @Test
    void bulkPaletteFillInvalidatesStationaryWater() {
        try (var g = new Grid()) {
            g.put(P, WATER);
            assertTrue(g.water.prepare(g.level, HULL));
            assertFalse(g.water.state(P).isEmpty());
            var states = g.section(P).getStates();
            states.fillUnchecked(4, 0, 4, 4, 0, 4, Blocks.AIR.defaultBlockState());
            assertTrue(g.water.prepare(g.level, HULL));
            assertTrue(g.water.state(P).isEmpty());
        }
    }

    @Test
    void mixedEffectsAlwaysUseOriginalSweepAndNonWaterFallsBack() {
        try (var g = new Grid()) {
            g.put(P.west(), WATER);
            for (Block special : List.of(Blocks.NETHER_PORTAL, Blocks.BUBBLE_COLUMN, Blocks.CACTUS,
                    Blocks.TRIPWIRE, Blocks.FIRE, Blocks.POWDER_SNOW, Blocks.MAGMA_BLOCK, Blocks.HONEY_BLOCK)) {
                g.put(P, special.defaultBlockState());
                assertTrue(g.water.prepare(g.level, HULL));
                assertFalse(g.water.collect(new InsideBlockEffectApplier.StepBasedCollector(), g.interaction), special.toString());
            }
            g.put(P, Blocks.LAVA.defaultBlockState());
            assertFalse(g.water.prepare(g.level, HULL));
            assertFalse(g.water.collect(new InsideBlockEffectApplier.StepBasedCollector(), g.interaction));
            assertFalse(g.water.prepare(g.level, HULL.inflate(2)));
            assertFalse(StationaryBoatWater.supports(AbstractBoat.class));
        }
    }

    @Test
    void checksAdjacentChunksBelowAboveOwnerAndReplacementEveryPass() {
        try (var g = new Grid()) {
            var box = HULL.move(-3, 0, -3);
            var p = new BlockPos(0,64,0);
            g.put(p, WATER);
            assertFalse(g.water.prepare(g.level, box));
            g.column(-1,0); g.column(0,-1); g.column(-1,-1);
            assertTrue(g.water.prepare(g.level, box));
            var initial = g.water.flow(g.level, p);
            assertEquals(Vec3.ZERO, initial);
            g.put(p.west().below(), WATER);
            assertTrue(g.water.prepare(g.level, box));
            assertNotEquals(initial, g.water.flow(g.level,p));
            assertEquals(WATER.getFluidState().getFlow(g.level,p),g.water.flow(g.level,p));
            g.put(p.above(), WATER);
            assertTrue(g.water.prepare(g.level, box));
            assertEquals(1.0F, g.water.height(p));
            g.column(0,0);
            assertTrue(g.water.prepare(g.level, box));
            assertTrue(g.water.state(p).isEmpty());
            g.region.captureTreeGeneration = true;
            assertFalse(g.water.prepare(g.level, box));
            g.region.captureTreeGeneration = false;
            g.threads.when(() -> TickThread.isTickThreadFor(g.level,-1,-1,1,1)).thenReturn(false);
            assertFalse(g.water.prepare(g.level, box));
        }
    }

    @Test
    void waterLevelAndFlowMatchLiveUpdatesIncludingFallingWater() {
        try (var g = new Grid()) {
            for (int id = 0; id < 16; ++id) {
                var state = WATER.setValue(LiquidBlock.LEVEL, id);
                g.put(P,state);
                g.put(P.north(), id % 2 == 0 ? Blocks.STONE.defaultBlockState() : WATER);
                g.put(P.above(), id % 3 == 0 ? WATER : Blocks.AIR.defaultBlockState());
                for (int pass = 0; pass < 2; ++pass) {
                    assertTrue(g.water.prepare(g.level,HULL));
                    var fluid = state.getFluidState();
                    assertSame(fluid,g.water.state(P));
                    assertEquals(fluid.getHeight(g.level,P),g.water.height(P));
                    assertEquals(fluid.getFlow(g.level,P),g.water.flow(g.level,P));
                }
            }
        }
    }

    @Test
    void liveAndCachedTrackersKeepEyeHeightAndCurrentIdentical() {
        try (var g = new Grid()) {
            var boat = mock(Boat.class);
            when(boat.getBoundingBox()).thenReturn(HULL);
            when(boat.getFluidInteractionBox()).thenReturn(HULL.deflate(0.001));
            when(boat.getBlockX()).thenReturn(4);
            when(boat.getBlockZ()).thenReturn(4);
            when(boat.getEyeY()).thenReturn(64.6);
            when(boat.level()).thenReturn(g.level);
            when(boat.getDeltaMovement()).thenReturn(Vec3.ZERO);
            when(boat.lophine$waterFor(any())).thenAnswer(i -> g.water.prepare(g.level, HULL) ? g.water : null);
            var normal = new EntityFluidInteraction();
            var cached = new EntityFluidInteraction();
            var impulses = new ArrayList<Vec3>();
            doAnswer(i -> { impulses.add(i.getArgument(0)); return null; }).when(boat).addDeltaMovement(any());
            for (int tick = 0; tick < 50; ++tick) {
                if (tick % 5 == 0) g.put(P, WATER.setValue(LiquidBlock.LEVEL,(tick / 5) % 8));
                if (tick % 4 == 0) g.put(P.east(), tick % 8 == 0 ? WATER : Blocks.AIR.defaultBlockState());
                boolean ignore = tick % 3 == 0;
                when(boat.lophine$isStationaryInWater()).thenReturn(false);
                boolean found = normal.update(boat, ignore);
                impulses.clear();
                normal.applyCurrentsTo(boat);
                var expected = List.copyOf(impulses);
                when(boat.lophine$isStationaryInWater()).thenReturn(true);
                assertEquals(found, cached.update(boat, ignore));
                impulses.clear();
                cached.applyCurrentsTo(boat);
                assertEquals(expected,impulses);
                assertEquals(normal.getFluidPos(FluidTags.WATER), cached.getFluidPos(FluidTags.WATER));
                assertEquals(normal.isInFluid(), cached.isInFluid());
                assertEquals(normal.getFluidHeight(FluidTags.WATER),cached.getFluidHeight(FluidTags.WATER));
                assertEquals(normal.isEyeInFluid(FluidTags.WATER),cached.isEyeInFluid(FluidTags.WATER));
            }
        }
    }

    @Test
    void realBoatEntryRequiresEmptyStillAndRechecksAfterPickup() throws Exception {
        try (var g = new Grid()) {
            var boat = mock(Boat.class);
            var wet = AbstractBoat.class.getDeclaredField("lophine$stationaryInWater");
            wet.setAccessible(true);
            wet.setBoolean(boat,true);
            when(boat.level()).thenReturn(g.level);
            when(boat.getDeltaMovement()).thenReturn(Vec3.ZERO);
            when(boat.lophine$waterFor(any())).thenCallRealMethod();
            when(boat.lophine$collectStationary(any(),any(),any())).thenCallRealMethod();
            g.put(P,WATER);
            var effects = new InsideBlockEffectApplier.StepBasedCollector();
            assertTrue(boat.lophine$collectStationary(HULL,effects,g.interaction));
            when(boat.isVehicle()).thenReturn(true);
            assertNull(boat.lophine$waterFor(HULL));
            when(boat.isVehicle()).thenReturn(false);
            when(boat.getDeltaMovement()).thenReturn(new Vec3(0,0,1.0E-10));
            assertNull(boat.lophine$waterFor(HULL));
            when(boat.getDeltaMovement()).thenReturn(Vec3.ZERO);
            g.put(P,Blocks.BUBBLE_COLUMN.defaultBlockState());
            assertFalse(boat.lophine$collectStationary(HULL,effects,g.interaction));
            g.put(P,WATER);
            assertTrue(boat.lophine$collectStationary(HULL,effects,g.interaction));
            wet.setBoolean(boat,false);
            assertNull(boat.lophine$waterFor(HULL));
        }
    }

    @Test
    void waterContactMatchesLiveFluidBoxAtFractionalAndLayerBoundaries() {
        try(var g = new Grid()) {
            var usage = new InsideBlockEffectApplier.StepBasedCollector();
            var entity = mock(Entity.class);
            when(entity.isAlive()).thenReturn(true);
            int expected = 0;
            for(int level=0;level<8;++level) {
                var state = WATER.setValue(LiquidBlock.LEVEL,level);
                g.put(P,state);
                var box = state.getFluidState().getAABB(g.level,P);
                for(double offset : new double[]{-0.125, -1.0E-6, -1.0E-7, 0, 1.0E-7, 1.0E-6, 0.125}) {
                    AABB hull = HULL.move(0,box.maxY - HULL.minY + offset,0);
                    assertTrue(g.water.prepare(g.level,hull));
                    assertTrue(g.water.collect(usage, g.interaction));
                    usage.applyAndClear(entity);
                    if (hull.deflate(1.0E-5F).minY < 65 && hull.collidedAlongVector(Vec3.ZERO,List.of(box))) ++expected;
                    verify(entity,times(expected)).clearFire();
                }
            }
        }
    }

    @Test
    void singleChunkSearchSeesLiveMovementRemovalAndReinsertionInOrder() {
        var level = mock(ServerLevel.class);
        var lookup = mock(EntityLookup.class);
        var slice = new ChunkEntitySlices(level,0,0,FullChunkStatus.ENTITY_TICKING,new ChunkData(),-4,19);
        when(lookup.getChunk(0,0)).thenReturn(slice);
        var query = new BoatPickup();
        var box = query.bounds(HULL);
        assertEquals(HULL.inflate(0.2F,-0.01F,0.2F),box);
        var boat = mock(Boat.class);
        var candidates = new ArrayList<Entity>();
        for(int i=0;i<12;i++) {
            var mob = mock(Mob.class);
            when(mob.getId()).thenReturn(1+i);
            doReturn(EntityTypes.ZOMBIE).when(mob).getType();
            when(mob.getBoundingBox()).thenReturn(HULL);
            assertTrue(slice.addEntity(mob,4));
            candidates.add(mob);
        }
        Predicate<Entity> selector = e -> e.getId() % 3 != 0;
        for(int tick=0;tick<80;tick++) {
            if(tick==12) assertTrue(slice.removeEntity(candidates.get(3),4));
            if(tick==28) assertTrue(slice.addEntity(candidates.get(3),4));
            when(candidates.getFirst().getBoundingBox()).thenReturn((tick & 1)==0 ? HULL : HULL.move(2,0,0));
            var expected = new ArrayList<Entity>();
            slice.getEntities(boat,box,expected,selector);
            assertTrue(query.singleChunk());
            assertEquals(expected,query.collectSingle(lookup,boat,selector));
            query.release();
        }
        verify(lookup,times(80)).getChunk(0,0);
        slice.status = FullChunkStatus.INACCESSIBLE;
        assertTrue(query.collectSingle(lookup,boat,selector).isEmpty());
        query.release();
    }

    @Test
    void crossingPaddedBoundaryUsesOriginalLookupAndDoesNotKeepResults() {
        var lookup = mock(EntityLookup.class);
        var boat = mock(Boat.class);
        var query = new BoatPickup();
        var other = mock(Mob.class);
        Predicate<Entity> selector = e -> true;
        var level = mock(ServerLevel.class);
        var hull = HULL.move(-3,0,-3);
        when(boat.getBoundingBox()).thenReturn(hull);
        AABB box = query.bounds(hull);
        assertFalse(query.singleChunk());
        when(level.getEntities(same(boat),same(box),any())).thenReturn(List.of(other),List.of());
        assertEquals(List.of(other),query.find(level,boat));
        query.release();
        assertTrue(query.find(level,boat).isEmpty());
        query.release();
        verify(level,times(2)).getEntities(same(boat),same(box),any());
        verify(level,never()).moonrise$getEntityLookup();
        query.bounds(HULL.move(-16,0,-16));
        assertTrue(query.singleChunk());
        assertTrue(query.collectSingle(lookup,boat,selector).isEmpty());
        verify(lookup).getChunk(-1,-1);
    }

    @Test
    void nestedPickupAndExceptionsCannotStealOrRetainTheOuterList() throws Exception {
        var level = mock(ServerLevel.class);
        var lookup = mock(EntityLookup.class);
        var boat = mock(Boat.class, i -> "getMaxPassengers".equals(i.getMethod().getName()) ? 2 : RETURNS_DEFAULTS.answer(i));
        var outer = mock(Mob.class);
        var inner = mock(Mob.class);
        var slices = mock(ChunkEntitySlices.class);
        slices.status = FullChunkStatus.FULL;
        when(level.moonrise$getEntityLookup()).thenReturn(lookup);
        when(lookup.getChunk(0,0)).thenReturn(slices);
        when(boat.level()).thenReturn(level);
        when(boat.getBoundingBox()).thenReturn(HULL);
        when(boat.getPassengers()).thenReturn(com.google.common.collect.ImmutableList.of());
        when(boat.hasEnoughSpaceFor(any())).thenReturn(true);
        var pickup = AbstractBoat.class.getDeclaredMethod("lophine$pickupAndPush");
        pickup.setAccessible(true);
        var wet = AbstractBoat.class.getDeclaredField("lophine$stationaryInWater");
        wet.setAccessible(true);
        wet.setBoolean(boat,true);
        when(level.getEntities(same(boat),any(AABB.class),any())).thenReturn(List.of(inner));
        doAnswer(i -> {
            i.<List<Entity>>getArgument(2).add(outer);
            return null;
        }).when(slices).getEntities(same(boat),any(AABB.class),anyList(),any());
        doAnswer(i -> { pickup.invoke(boat); throw new IllegalStateException("cancel"); })
            .doReturn(false).when(outer).startRiding(boat);
        try(var threads = mockStatic(TickThread.class)) {
            var ex = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> pickup.invoke(boat));
            assertInstanceOf(IllegalStateException.class,ex.getCause());
            pickup.invoke(boat);
            verify(outer,times(2)).startRiding(boat);
            verify(inner,times(1)).startRiding(boat);
        }
    }

    @Test
    void exactCountersSeparateCancelledMountsFailedPlacementAndSharedRetries() throws Exception {
        var data = new Profiler(LProfilerRegistry.GLOBAL_REGISTRY,new ProfileGraph());
        var ctor = RegionizedProfiler.Handle.class.getDeclaredConstructor(Profiler.class,boolean.class,
            RegionizedProfiler.class, ThreadedRegionizer.ThreadedRegion.class);
        ctor.setAccessible(true);
        var handle = ctor.newInstance(data,false,null,null);
        var level = mock(ServerLevel.class);
        var mob = mock(Mob.class);
        var boat = mock(Boat.class);
        var other = mock(Entity.class);
        when(mob.level()).thenReturn(level);
        when(mob.startRiding(boat)).thenReturn(false,true,true);
        when(mob.getVehicle()).thenReturn(boat,(Entity)null);
        when(boat.hasPassenger(mob)).thenReturn(true);
        var loads = new PortalChunkLoads(level);
        List<Consumer<List<ChunkAccess>>> calls = new ArrayList<>();
        doAnswer(i -> {calls.add(i.getArgument(4)); return null;})
            .when(level).moonrise$loadChunksAsync(any(BlockPos.class),anyInt(),eq(ChunkStatus.EMPTY),any(),any());
        try(var scheduler = mockStatic(TickRegionScheduler.class); var threads = mockStatic(TickThread.class)) {
            scheduler.when(TickRegionScheduler::getProfiler).thenReturn(handle);
            threads.when(() -> TickThread.isTickThreadFor(level,0,0,0,0)).thenReturn(true);
            handle.startTick();
            BoatProfile.tryMount(boat,other);
            for (int i=0;i<3;i++) BoatProfile.tryMount(boat,mob);
            BoatProfile.portalRequest(other);
            BoatProfile.portalRequest(mob);
            BoatProfile.portalArrival(mob,level);
            mob.valid=true;
            BoatProfile.portalArrival(mob,level);
            when(mob.isRemoved()).thenReturn(true);
            BoatProfile.portalArrival(mob,level);
            for(int i=0;i<4;i++) loads.load(P,0,i/2,true,ignored -> {});
            assertEquals(2,calls.size());
            calls.get(0).accept(List.of(mock(LevelChunk.class)));
            calls.get(1).accept(List.of());
            assertEquals(3,calls.size());
            calls.get(2).accept(List.of(mock(LevelChunk.class)));
            handle.stopTick();
        }
        var lines = data.copyAccumulated().dumpToString();
        for (var metric : Map.of("Boat V2.6 mob pickup attempts",3,"Boat V2.6 mob pickups",1,
                "Portal V2.6 mob requests",1,"Portal V2.6 mob arrivals",1,"Portal V2.6 joined preloads",2,
                "Portal V2.6 shared preloads",1,"Portal V2.6 preload retries",1).entrySet()) {
            assertTrue(lines.stream().anyMatch(line -> line.contains(metric.getKey()) && line.endsWith("sum " + metric.getValue())),lines.toString());
        }
        verify(other).startRiding(boat);
        verify(mob,times(3)).startRiding(boat);
    }
}
