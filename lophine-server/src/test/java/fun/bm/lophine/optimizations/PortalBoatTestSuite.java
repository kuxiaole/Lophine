package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.poi_lookup.PoiAccess;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier.StepBasedCollector;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.entity.InsideBlockEffectType.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PortalBoatTestSuite {
    @BeforeAll
    static void bootstrap() {
        org.bukkit.support.RegistryHelper.setup(net.minecraft.world.flag.FeatureFlags.VANILLA_SET);
    }

    private static List<BlockPos> find(FarmTestData data, BlockPos origin, int range, boolean load, double bound) {
        var records = new ArrayList<PoiRecord>();
        PoiAccess.findClosestPoiDataRecords(data, t -> true, (t, p) -> p.getX() != 3, origin, range, bound,
            PoiManager.Occupancy.ANY, load, records);
        return records.stream().map(PoiRecord::getPos).toList();
    }

    @Test
    void portalSearchPreservesAllResultsTiesAndExactSectionOrder() {
        var data = FarmTestData.create();
        data.trace = true;
        var random = new Random(7882);
        assertTrue(find(data, BlockPos.ZERO, 128, true, Double.MAX_VALUE).isEmpty());
        assertEquals(6936, data.visited.size());
        assertEquals(6936L, data.visited.longStream().distinct().count());
        for (int i = 0; i < 72; i++) {
            if (i == 6) {
                for (var pos : List.of(new BlockPos(-1, 64, 0), new BlockPos(1, 64, 0), new BlockPos(0, 63, 0),
                        new BlockPos(0, 65, 0))) data.populate(pos);
            }
            if (i == 10) {
                for (int j = 0; j < 480; j++) {
                    data.populate(new BlockPos(random.nextInt(380) - 190, random.nextInt(384) - 64, random.nextInt(380) - 190));
                }
            }
            BlockPos origin = i >= 6 && i < 10 ? new BlockPos(0, 64, 0)
                : new BlockPos(random.nextInt(160) - 80, random.nextInt(600) - 150, random.nextInt(160) - 80);
            int radius = new int[]{128, 16, 0, 48, 127, 160, 128, 17}[i % 8];
            double bound = i % 5 == 2 ? 500.0 : Double.MAX_VALUE;
            boolean load = (i & 1) == 0;
            data.visited.clear();
            List<BlockPos> original;
            try (var disabled = mockStatic(PoiSectionQueue.class)) {
                original = find(data, origin, radius, load, bound);
            }
            if (i == 6) assertEquals(4, original.size());
            long[] trace = data.visited.toLongArray();
            data.visited.clear();
            assertEquals(original, find(data, origin, radius, load, bound), "portal results " + i);
            assertArrayEquals(trace, data.visited.toLongArray(), "visited sections " + i);
        }
    }

    @Test
    void portalScratchIsBoundedAndNestedCallsCannotOverwriteAnActiveQueue() {
        var outer = PoiSectionQueue.borrowPortal(0, 0, 0, -8, -4, -8, 8, 19, 8);
        assertNotNull(outer);
        var inner = PoiSectionQueue.borrowPortal(1, 1, 1, -1, -4, -1, 1, 19, 1);
        assertNotNull(inner);
        assertNotSame(outer, inner);
        inner.recycle();
        assertEquals(0L, outer.next());
        outer.expand(0, 0, 0);
        for (int i = 0; i < 6; ++i) {
            assertTrue(outer.hasNext());
            outer.next();
        }
        assertFalse(outer.hasNext());
        outer.recycle();
        assertNull(PoiSectionQueue.borrowPortal(0, 0, 0, -10, -4, -10, 10, 19, 10));
        assertNull(PoiSectionQueue.borrowPortal(0, -5, 0, -8, -4, -8, 8, 19, 8));
    }

    @Test
    void sparseEffectsKeepBeforeAfterOrderLatestPositionEmptyStepsAndDeath() {
        var target = mock(Entity.class);
        var actual = new ArrayList<String>();
        when(target.isAlive()).thenReturn(true);
        doAnswer(inv -> actual.add("lava " + inv.<BlockPos>getArgument(0).getX())).when(target).lavaIgnite(any(BlockPos.class));
        doAnswer(inv -> actual.add("water")).when(target).clearFire();
        var effects = new StepBasedCollector();
        var pos = new BlockPos.MutableBlockPos(1, 0, 0);
        effects.advanceStep(0, pos);
        effects.advanceStep(1, pos);
        effects.apply(EXTINGUISH);
        effects.apply(EXTINGUISH);
        effects.runAfter(LAVA_IGNITE, entity -> actual.add("after"));
        effects.runBefore(LAVA_IGNITE, entity -> actual.add("before"));
        effects.apply(LAVA_IGNITE);
        effects.advanceStep(1, pos.set(2, 0, 0));
        effects.apply(LAVA_IGNITE);
        effects.advanceStep(2, pos.set(3, 0, 0));
        effects.runBefore(FREEZE, entity -> actual.add("before only"));
        effects.runAfter(CLEAR_FREEZE, entity -> actual.add("after only"));
        effects.applyAndClear(target);
        effects.applyAndClear(target);
        assertEquals(List.of("before", "lava 2", "after", "water", "before only", "after only"), actual);
        effects.advanceStep(0, pos);
        effects.apply(EXTINGUISH);
        when(target.isAlive()).thenReturn(false);
        effects.applyAndClear(target);
        when(target.isAlive()).thenReturn(true);
        effects.applyAndClear(target);
        assertEquals(6, actual.size());
    }

    @Test
    void onlyStationaryEmptyDenseWaterBoatsQualify() throws Exception {
        var boat = mock(AbstractBoat.class);
        var level = mock(ServerLevel.class);
        when(boat.level()).thenReturn(level);
        when(boat.blockPosition()).thenReturn(BlockPos.ZERO);
        when(level.getCurrentWorldData()).thenReturn(mock(io.papermc.paper.threadedregions.RegionizedWorldData.class));
        when(boat.getDeltaMovement()).thenReturn(Vec3.ZERO);
        var test = AbstractBoat.class.getDeclaredMethod("lophine$checkStationaryWater");
        test.setAccessible(true);
        try (var density = mockStatic(DenseBoatOptimizations.class)) {
            boat.status = AbstractBoat.Status.IN_WATER;
            assertEquals(false, test.invoke(boat));
            density.when(() -> DenseBoatOptimizations.isDense(level, BlockPos.ZERO)).thenReturn(true);
            for (var status : AbstractBoat.Status.values()) {
                boat.status = status;
                assertEquals(status != AbstractBoat.Status.ON_LAND && status != AbstractBoat.Status.IN_AIR, test.invoke(boat));
            }
            boat.status = AbstractBoat.Status.UNDER_FLOWING_WATER;
            when(boat.isVehicle()).thenReturn(true);
            assertEquals(false, test.invoke(boat));
            when(boat.isVehicle()).thenReturn(false);
            when(boat.getDeltaMovement()).thenReturn(new Vec3(0.0001, 0, 0));
            assertEquals(false, test.invoke(boat));
        }
    }

    @Test
    void duplicateProtectionRemainsForMultipleMovementsAndBothPassesStillFire() throws Exception {
        var level = mock(Level.class);
        var state = mock(BlockState.class);
        var pos = new Vec3(4, 64, 4);
        var box = new AABB(3.3125, 64, 3.3125, 4.6875, 64.5625, 4.6875);
        var boat = mock(AbstractBoat.class, invocation -> switch (invocation.getMethod().getName()) {
            case "isAffectedByBlocks", "isAlive", "lophine$isStationaryInWater" -> true;
            case "makeBoundingBox" -> box;
            case "level" -> level;
            default -> RETURNS_DEFAULTS.answer(invocation);
        });
        // The Folia ownership guard uses Entity.level directly, not the virtual accessor.
        var worldField = Entity.class.getDeclaredField("level");
        worldField.setAccessible(true);
        worldField.set(boat, level);
        var field = Entity.class.getDeclaredField("visitedBlocks");
        field.setAccessible(true);
        var visited = spy(new LongOpenHashSet());
        field.set(boat, visited);
        var movement = Class.forName("net.minecraft.world.entity.Entity$Movement").getDeclaredConstructor(Vec3.class, Vec3.class);
        movement.setAccessible(true);
        var check = Entity.class.getDeclaredMethod("checkInsideBlocks", List.class, StepBasedCollector.class);
        check.setAccessible(true);
        var effects = new StepBasedCollector();
        var segment = movement.newInstance(pos, pos);
        var calls = new ArrayList<BlockPos>();
        when(level.getBlockState(any(BlockPos.class))).thenReturn(state);
        when(state.getEntityInsideCollisionShape(eq(level), any(BlockPos.class), eq(boat))).thenReturn(Shapes.block());
        doAnswer(inv -> calls.add(inv.<BlockPos>getArgument(1).immutable()))
            .when(state).entityInside(eq(level), any(BlockPos.class), eq(boat), eq(effects), anyBoolean());
        try (var threads = mockStatic(TickThread.class)) {
            threads.when(() -> TickThread.isTickThreadFor(eq(level), any(BlockPos.class), eq(16))).thenReturn(true);
            check.invoke(boat, List.of(segment), effects);
            var first = List.copyOf(calls);
            assertEquals(4L, first.stream().distinct().count());
            calls.clear();
            check.invoke(boat, List.of(segment), effects);
            assertEquals(first, calls);
            verify(visited, never()).add(anyLong());
            calls.clear();
            check.invoke(boat, List.of(segment, segment), effects);
            assertEquals(first, calls);
            verify(visited, times(8)).add(anyLong());
            calls.clear();
            check.invoke(boat, List.of(movement.newInstance(pos.add(0.000001, 0, 0), pos)), effects);
            verify(visited, times(12)).add(anyLong());
            assertEquals(first, calls);
        }
    }
}
