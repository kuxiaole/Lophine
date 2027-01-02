package fun.bm.lophine.optimizations;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.poi.PoiChunk;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import ca.spottedleaf.moonrise.patches.poi_lookup.PoiAccess;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityFluidInteraction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat.Status;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BoatParityTestSuite {
    @BeforeAll
    static void bootstrap() {
        org.bukkit.support.RegistryHelper.setup(net.minecraft.world.flag.FeatureFlags.VANILLA_SET);
    }

    @Test
    void stationarySweepMatchesVanillaOrderStopAndTranslatedShapes() {
        var random = new Random(250316);
        var shapes = List.of(Shapes.empty(), Shapes.block(), Shapes.box(0, 0, 0, 1, 0.5, 1),
            Shapes.box(0.1, 0, 0, 0.7, 1, 0.9).move(0.005, 0.2, -0.2),
            Shapes.or(Shapes.box(0, 0, 0, 0.25, 1, 1), Shapes.box(0.75, 0, 0, 1, 1, 1)));
        for (int i = 0; i < 2000; i++) {
            int x = random.nextInt(59999990) - 29999995, z = random.nextInt(59999990) - 29999995;
            double y = switch (i & 7) {
                case 0 -> 64.0;
                case 1 -> 64.5 - 1.0E-7;
                case 2 -> 64.5 + 1.0E-7;
                default -> 63.5 + 2 * random.nextDouble();
            };
            var hull = new AABB(x - 0.6875, y, z - 0.6875, x + 0.6875, y + 0.5625, z + 0.6875);
            var block = new BlockPos(x, 64, z);
            var shape = shapes.get(i % shapes.size());
            assertEquals(hull.collidedAlongVector(Vec3.ZERO, shape.move(new Vec3(block)).toAabbs()),
                StationaryBoatSweep.intersects(hull, shape, block));
            var fluid = new AABB(x, 64, z, x + 1, 64.5, z + 1);
            assertEquals(hull.collidedAlongVector(Vec3.ZERO, List.of(fluid)), StationaryBoatSweep.intersects(hull, fluid));
            var expected = new ArrayList<BlockPos>();
            var actual = new ArrayList<BlockPos>();
            int limit = i % 11 + 1;
            boolean complete = BlockGetter.forEachBlockIntersectedBetween(Vec3.ZERO, Vec3.ZERO, hull,
                (p, step) -> expected.add(p.immutable()) && expected.size() < limit);
            assertEquals(complete, StationaryBoatSweep.visit(hull, (p, step) -> {
                assertEquals(0, step);
                return actual.add(p.immutable()) && actual.size() < limit;
            }));
            assertEquals(expected, actual);
        }
    }

    @Test
    void crossingAChunkOrChangingWorldChecksOwnershipAgain() {
        Level first = mock(Level.class), second = mock(Level.class);
        try (var threads = mockStatic(TickThread.class)) {
            var sweep = new StationaryBoatSweep();
            var p = new BlockPos(-1, 60, 15);
            threads.when(() -> TickThread.isTickThreadFor(first, p, 16)).thenReturn(true);
            assertTrue(sweep.owns(first, p));
            assertTrue(sweep.owns(first, new BlockPos(-16, 61, 0)));
            assertFalse(sweep.owns(first, p.east()));
            assertFalse(sweep.owns(first, p.south()));
            assertFalse(sweep.owns(second, p));
            assertFalse(new StationaryBoatSweep().owns(first, new BlockPos(-16, 61, 0)));
        }
    }

    private static FluidState fluid(Level level, float height, boolean source) {
        var fluid = mock(FluidState.class);
        when(fluid.is(FluidTags.WATER)).thenReturn(true);
        when(fluid.getHeight(eq(level), any(BlockPos.class))).thenReturn(height);
        when(fluid.isSource()).thenReturn(source);
        return fluid;
    }

    @Test
    void readsLiveWaterOnceInOneLayerAndKeepsPriorityAndBuoyancy() throws Exception {
        var boat = mock(AbstractBoat.class);
        var level = mock(Level.class);
        when(boat.level()).thenReturn(level);
        when(boat.getStatus()).thenCallRealMethod();
        var water = AbstractBoat.class.getDeclaredField("waterLevel");
        water.setAccessible(true);
        var low = fluid(level, 0.125f, false);
        var mid = fluid(level, 0.5f, false);
        var high = fluid(level, 1.0f, true);
        var flowing = fluid(level, 0.96f, false);
        var states = new FluidState[]{low, mid, low, low};
        var cells = new ArrayList<BlockPos>();
        when(level.getFluidState(any(BlockPos.class))).thenAnswer(call -> {
            BlockPos p = call.getArgument(0);
            cells.add(p.immutable());
            return p.getY() == 64 ? states[p.getX() * 2 + p.getZ()] : low;
        });
        when(boat.getBoundingBox()).thenReturn(new AABB(0.3, 64.25, 0.3, 1.7, 64.8125, 1.7));
        assertEquals(Status.IN_WATER, boat.getStatus());
        assertEquals(64.5, water.getDouble(boat));
        assertEquals(4, cells.size());
        states[1] = low;
        assertEquals(Status.IN_AIR, boat.getStatus());
        states[1] = high;
        assertEquals(Status.UNDER_WATER, boat.getStatus());
        assertEquals(64.8125, water.getDouble(boat));
        states[3] = flowing;
        assertEquals(Status.UNDER_FLOWING_WATER, boat.getStatus());
        cells.clear();
        when(boat.getBoundingBox()).thenReturn(new AABB(0.3, 64.65, 0.3, 1.7, 65.2125, 1.7));
        assertEquals(Status.IN_WATER, boat.getStatus());
        assertEquals(65.0, water.getDouble(boat));
        assertEquals(8, cells.size());
    }

    @Test
    void portalColumnsArePrivateToOneSearchAndRecheckedAfterCallbacks() throws Exception {
        var level = mock(ServerLevel.class);
        when(level.getMinSectionY()).thenReturn(-4);
        when(level.getMaxSectionY()).thenReturn(19);
        var scheduler = mock(ChunkTaskScheduler.class);
        var holders = mock(ChunkHolderManager.class);
        Field field = ChunkTaskScheduler.class.getDeclaredField("chunkHolderManager");
        field.setAccessible(true);
        field.set(scheduler, holders);
        when(level.moonrise$getChunkTaskScheduler()).thenReturn(scheduler);
        when(level.getPoiManager()).thenReturn(mock(PoiManager.class));
        var first = new PoiChunk(level, 0, 0, -4, 19);
        var second = new PoiChunk(level, 0, 0, -4, 19);
        var ref = FarmTestData.create();
        first.getOrCreateSection(0).add(BlockPos.ZERO, ref.type);
        var above = new BlockPos(0, 16, 0);
        second.getOrCreateSection(1).add(above, ref.type);
        when(holders.getPoiChunkIfLoaded(0, 0, true)).thenReturn(first, second);
        try (var dummy = mockConstruction(SimpleRegionStorage.class); var threads = mockStatic(TickThread.class)) {
            var storage = new PoiManager(null, null, null, false, null, level);
            var found = new ArrayList<PoiRecord>();
            PoiAccess.findClosestPoiDataRecords(storage, t -> true, (t,p) -> !p.equals(BlockPos.ZERO), BlockPos.ZERO, 0,
                Double.MAX_VALUE, PoiManager.Occupancy.ANY, true, found);
            assertEquals(List.of(above), found.stream().map(PoiRecord::getPos).toList());
            var empty = new PoiChunk(level, 0, 0, -4, 19);
            when(holders.getPoiChunkIfLoaded(0, 0, true)).thenReturn(empty);
            clearInvocations(holders);
            found.clear();
            PoiAccess.findClosestPoiDataRecords(storage, t -> true, null, BlockPos.ZERO, 0,
                Double.MAX_VALUE, PoiManager.Occupancy.ANY, true, found);
            assertTrue(found.isEmpty());
            verify(holders, times(1)).getPoiChunkIfLoaded(0, 0, true);
        }
    }

    @Test
    void hopperHandlesPowerChangesItemLimitsAndInventoryReplacement() throws Exception {
        var state = Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.ENABLED, true);
        var locked = state.setValue(HopperBlock.ENABLED, false);
        var hopper = new HopperBlockEntity(BlockPos.ZERO, state);
        var enabled = HopperBlockEntity.class.getDeclaredMethod("lophine$isEnabled", BlockState.class);
        var full = HopperBlockEntity.class.getDeclaredMethod("getFullState", HopperBlockEntity.class);
        var list = HopperBlockEntity.class.getDeclaredMethod("lophine$stacks");
        enabled.setAccessible(true);
        full.setAccessible(true);
        list.setAccessible(true);
        assertEquals(true, enabled.invoke(hopper, state));
        hopper.setBlockState(locked);
        assertEquals(false, enabled.invoke(hopper, locked));
        assertEquals(true, enabled.invoke(hopper, state));
        assertEquals(0, full.invoke(null, hopper));
        var original = list.invoke(hopper);
        assertSame(original, list.invoke(hopper));
        var slots = NonNullList.withSize(5, ItemStack.EMPTY);
        hopper.setInventoryLithium(slots);
        slots.set(0, new ItemStack(Items.IRON_INGOT, 64));
        assertEquals(1, full.invoke(null, hopper));
        for (int i = 1; i < 5; ++i) slots.set(i, new ItemStack(Items.ENDER_PEARL, 16));
        assertEquals(2, full.invoke(null, hopper));
        slots.set(3, new ItemStack(Items.ENDER_PEARL, 17));
        assertEquals(1, full.invoke(null, hopper));
        assertNotSame(original, list.invoke(hopper));
        assertSame(hopper.getInventoryLithium(), list.invoke(hopper));
    }

    @Test
    void hardCollidersStillResyncAndMovingEntitiesKeepRelativePackets() {
        var entity = mock(Entity.class);
        var data = mock(SynchedEntityData.class);
        var sync = mock(ServerEntity.Synchronizer.class);
        when(entity.getEntityData()).thenReturn(data);
        when(data.packDirty()).thenReturn(null);
        when(entity.trackingPosition()).thenReturn(Vec3.ZERO);
        when(entity.getDeltaMovement()).thenReturn(Vec3.ZERO);
        when(entity.getInterpolation()).thenReturn(net.minecraft.world.entity.InterpolationHandler.NO_OP);
        var tracker = new ServerEntity(mock(ServerLevel.class), entity, net.minecraft.world.entity.UpdateInterval.periodic(1), true, sync, Set.of());
        when(entity.moonrise$isHardColliding()).thenReturn(true);
        tracker.sendChanges();
        tracker.sendChanges();
        verify(sync, times(2)).sendToTrackingPlayers(any(ClientboundEntityPositionSyncPacket.class));
        when(entity.moonrise$isHardColliding()).thenReturn(false);
        when(entity.trackingPosition()).thenReturn(new Vec3(1,0,0));
        tracker.sendChanges();
        verify(sync).sendToTrackingPlayers(any(ClientboundMoveEntityPacket.Pos.class));
        when(entity.getRequiresPrecisePosition()).thenReturn(true);
        tracker.sendChanges();
        verify(sync, times(3)).sendToTrackingPlayers(any(ClientboundEntityPositionSyncPacket.class));
    }

    @Test
    void everyPickupPassImmediatelyOffersNewMobsButNeverStealsPassengers() throws Exception {
        var level = mock(ServerLevel.class);
        var boat = mock(AbstractBoat.class, call -> switch (call.getMethod().getName()) {
            case "getMaxPassengers" -> 2;
            case "getPassengers" -> com.google.common.collect.ImmutableList.of();
            case "hasEnoughSpaceFor" -> true;
            case "level" -> level;
            case "getBoundingBox" -> new AABB(0,0,0,1.375,0.5625,1.375);
            default -> RETURNS_DEFAULTS.answer(call);
        });
        var free = mock(LivingEntity.class);
        var riding = mock(LivingEntity.class);
        when(riding.isPassenger()).thenReturn(true);
        when(level.getEntities(eq(boat), any(AABB.class), any())).thenReturn(List.of(free, riding));
        var pickup = AbstractBoat.class.getDeclaredMethod("lophine$pickupAndPush");
        pickup.setAccessible(true);
        for (int i = 0; i < 80; i++) pickup.invoke(boat);
        verify(level, times(80)).getEntities(eq(boat), any(AABB.class), any());
        verify(free, times(80)).startRiding(boat);
        verify(riding, never()).startRiding(boat);
        verify(boat, times(80)).push(riding);
    }

    @Test
    void liveChunkFluidReadsObserveChangesAndRespectMissingNeighbours() {
        var boat = mock(AbstractBoat.class);
        var level = mock(ServerLevel.class);
        var chunk = mock(LevelChunk.class);
        var section = mock(LevelChunkSection.class);
        when(boat.level()).thenReturn(level);
        when(boat.lophine$isStationaryInWater()).thenReturn(true);
        var box = new AABB(3.3, 64, 3.3, 4.7, 64.5625, 4.7);
        when(boat.getFluidInteractionBox()).thenReturn(box);
        when(boat.getBoundingBox()).thenReturn(box);
        when(level.isInValidBounds(any())).thenReturn(true);
        when(level.getChunk(0,0,ChunkStatus.FULL,false)).thenReturn(chunk);
        when(chunk.getSections()).thenReturn(new LevelChunkSection[]{section});
        when(section.hasFluid()).thenReturn(true);
        var interaction = new EntityFluidInteraction();
        var source = Blocks.WATER.defaultBlockState().getFluidState();
        var air = Blocks.AIR.defaultBlockState().getFluidState();
        when(chunk.getFluidState(any(BlockPos.class))).thenReturn(source);
        when(level.getFluidState(any(BlockPos.class))).thenReturn(air);
        interaction.update(boat, true);
        assertTrue(interaction.isInFluid(FluidTags.WATER));
        when(chunk.getFluidState(any(BlockPos.class))).thenReturn(air);
        interaction.update(boat, true);
        assertFalse(interaction.isInFluid(FluidTags.WATER));
        when(chunk.getFluidState(any(BlockPos.class))).thenReturn(source);
        when(boat.getFluidInteractionBox()).thenReturn(box.move(-3.0,0,0));
        interaction.update(boat, true);
        assertFalse(interaction.isInFluid(FluidTags.WATER));
    }

    private static ConcurrentLinkedQueue<Consumer<List<ChunkAccess>>> intercept(ServerLevel level) {
        var calls = new ConcurrentLinkedQueue<Consumer<List<ChunkAccess>>>();
        doAnswer(call -> {
            calls.add(call.getArgument(4));
            return null;
        }).when(level).moonrise$loadChunksAsync(any(BlockPos.class), anyInt(), eq(ChunkStatus.EMPTY), eq(Priority.HIGH), any());
        return calls;
    }

    @Test
    void sharedLoadsDoNotCacheExitsOrMergeTicksWindowsPlayersOrReentrantCalls() throws ReflectiveOperationException {
        var level = mock(ServerLevel.class);
        var calls = intercept(level);
        var coordinator = new fun.bm.lophine.utils.PortalSearchChunkLoadCoordinator(level);
        var field = ServerLevel.class.getField("portalSearchChunkLoadCoordinator");
        field.setAccessible(true);
        field.set(level, coordinator);
        doAnswer(call -> {
            calls.add(call.getArgument(6));
            return null;
        }).when(level).moonrise$loadChunksAsync(eq(0), eq(0), eq(0), eq(0), eq(ChunkStatus.EMPTY), eq(Priority.HIGH), any());
        var loads = new PortalChunkLoads(level);
        var ids = new ArrayList<Integer>();
        var chunks = List.<ChunkAccess>of(mock(LevelChunk.class));
        try (var threads = mockStatic(TickThread.class)) {
            threads.when(() -> TickThread.isTickThreadFor(level,0,0,0,0)).thenReturn(true);
            loads.load(BlockPos.ZERO, 0, 5, true, list -> {
                ids.add(1);
                loads.load(BlockPos.ZERO, 0, 5, true, again -> ids.add(6));
            });
            loads.load(new BlockPos(15, 150, 15), 0, 5, true, list -> ids.add(2));
            loads.load(BlockPos.ZERO, 0, 6, true, list -> ids.add(3));
            loads.load(BlockPos.ZERO, 0, 5, false, list -> ids.add(4));
            assertEquals(1, coordinator.inFlightRequestCount());
            loads.load(new BlockPos(-1, 64, 0), 0, 5, true, list -> ids.add(5));
            assertEquals(4, calls.size());
            calls.remove().accept(chunks);
            assertEquals(List.of(1,2), ids);
            while (!calls.isEmpty()) calls.remove().accept(chunks);
            assertEquals(List.of(1,2,3,4,5,6), ids);
            assertEquals(0, coordinator.inFlightRequestCount());
        }
    }

    @Test
    void incompleteOrUnownedLoadsRetryFollowersAndFailuresDoNotLoseCallbacks() {
        var level = mock(ServerLevel.class);
        var calls = intercept(level);
        var loads = new PortalChunkLoads(level);
        var done = new AtomicInteger();
        var full = List.<ChunkAccess>of(mock(LevelChunk.class));
        try (var threads = mockStatic(TickThread.class)) {
            for (int i = 0; i < 2; i++) {
                loads.load(BlockPos.ZERO, 0, 5, true, l -> done.incrementAndGet());
                loads.load(BlockPos.ZERO, 0, 5, true, l -> done.incrementAndGet());
                calls.remove().accept(i == 0 ? List.of() : full);
                assertEquals(1, calls.size());
                calls.remove().accept(full);
            }
            assertEquals(4, done.get());
            threads.when(() -> TickThread.isTickThreadFor(level,0,0,0,0)).thenReturn(true);
            loads.load(BlockPos.ZERO, 0, 5, true, l -> { throw new IllegalStateException("test"); });
            loads.load(BlockPos.ZERO, 0, 5, true, l -> done.incrementAndGet());
            assertThrows(IllegalStateException.class, () -> calls.remove().accept(full));
            assertEquals(5, done.get());
            assertTrue(calls.isEmpty());
        }
    }

    @Test
    void rejectingASubmissionRetriesTheJoinedMobExactlyOnceAndReleasesTheWindow() {
        var level = mock(ServerLevel.class);
        var loads = new PortalChunkLoads(level);
        var attempts = new AtomicInteger();
        var delivered = new AtomicInteger();
        doAnswer(call -> {
            if (attempts.incrementAndGet() == 1) {
                loads.load(BlockPos.ZERO, 160, 9, true, l -> delivered.incrementAndGet());
                throw new IllegalStateException("rejected by scheduler");
            }
            call.<Consumer<List<ChunkAccess>>>getArgument(4).accept(List.of());
            return null;
        }).when(level).moonrise$loadChunksAsync(any(BlockPos.class), anyInt(), eq(ChunkStatus.EMPTY), eq(Priority.HIGH), any());
        assertThrows(IllegalStateException.class,
            () -> loads.load(BlockPos.ZERO, 160, 9, true, l -> fail("rejected request")));
        assertEquals(1, delivered.get());
        loads.load(BlockPos.ZERO, 160, 9, true, l -> delivered.incrementAndGet());
        assertEquals(2, delivered.get());
        assertEquals(3, attempts.get());
    }

    @Test
    void sharingCanBeDisabledWithoutChangingTheRequestOrItsCompletion() {
        var level = mock(ServerLevel.class);
        var calls = intercept(level);
        var loads = new PortalChunkLoads(level);
        boolean before = fun.bm.lophine.config.modules.optimizations.DenseBoatsConfig.sharePortalChunkLoads;
        try {
            fun.bm.lophine.config.modules.optimizations.DenseBoatsConfig.sharePortalChunkLoads = false;
            for (int i = 0; i < 5; ++i) loads.load(BlockPos.ZERO, 160, 7, true, l -> {});
            assertEquals(5, calls.size());
        } finally {
            fun.bm.lophine.config.modules.optimizations.DenseBoatsConfig.sharePortalChunkLoads = before;
        }
    }

    @Test
    void concurrentPreloadsCompleteEveryCallbackOnceAndKeepTheGroupBound() throws Exception {
        var level = mock(ServerLevel.class);
        var calls = intercept(level);
        var loads = new PortalChunkLoads(level);
        var ready = new CountDownLatch(1);
        var counter = new java.util.concurrent.atomic.AtomicIntegerArray(128);
        try (var executor = Executors.newFixedThreadPool(8)) {
            var futures = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 128; i++) {
                int id = i;
                futures.add(executor.submit(() -> {
                    ready.await();
                    loads.load(BlockPos.ZERO, 160, 77, true, list -> counter.incrementAndGet(id));
                    return null;
                }));
            }
            ready.countDown();
            for (var f : futures) f.get();
        }
        // Each group of sixteen starts immediately, even if the preceding load is pending.
        assertEquals(8, calls.size());
        var chunks = java.util.Collections.<ChunkAccess>nCopies(441, mock(LevelChunk.class));
        try (var threads = mockStatic(TickThread.class)) {
            threads.when(() -> TickThread.isTickThreadFor(level,-10,-10,10,10)).thenReturn(true);
            while (!calls.isEmpty()) calls.remove().accept(chunks);
        }
        for (int i = 0; i < counter.length(); ++i) assertEquals(1, counter.get(i));
        loads.load(BlockPos.ZERO, 160, 77, true, list -> counter.incrementAndGet(0));
        assertEquals(1, calls.size());
        calls.remove().accept(chunks);
        assertEquals(2, counter.get(0));
    }

    @Test
    void extinguishKeepsBeforeAfterOrderWhenCombinedWithOtherEffects() {
        var effects = new net.minecraft.world.entity.InsideBlockEffectApplier.StepBasedCollector();
        var mob = mock(Entity.class);
        when(mob.isAlive()).thenReturn(true);
        var calls = new ArrayList<String>();
        var water = net.minecraft.world.entity.InsideBlockEffectType.EXTINGUISH;
        doAnswer(inv -> calls.add("water")).when(mob).clearFire();
        effects.advanceStep(0, BlockPos.ZERO);
        effects.runBefore(water, e -> calls.add("before"));
        effects.apply(water);
        effects.apply(water);
        effects.runAfter(water, e -> calls.add("after"));
        effects.advanceStep(1, BlockPos.ZERO);
        effects.apply(water);
        effects.applyAndClear(mob);
        effects.applyAndClear(mob);
        assertEquals(List.of("before","water","after","water"), calls);
    }
}
