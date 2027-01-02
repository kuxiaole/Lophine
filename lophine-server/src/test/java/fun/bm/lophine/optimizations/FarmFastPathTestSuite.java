package fun.bm.lophine.optimizations;

import com.google.common.collect.ImmutableList;
import com.mojang.datafixers.util.Pair;
import fun.bm.lophine.config.modules.optimizations.IronFarmConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.schedule.Activity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FarmFastPathTestSuite {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @AfterEach
    void restore() {
        IronFarmConfig.enabled = IronFarmConfig.compactPoiSearch = IronFarmConfig.compactBrain = true;
    }

    @Test
    void identicalPoiVisitOrderAndResultsWithTiesPruningNegativeCoordinatesAndFallback() {
        var storage = FarmTestData.create();
        storage.trace = true;
        var random = new Random(4827);
        for (int i = 0; i < 450; i++) {
            storage.populate(new BlockPos(random.nextInt(160) - 80, random.nextInt(384) - 64, random.nextInt(160) - 80));
        }
        storage.populate(new BlockPos(-1, 64, 0));
        storage.populate(new BlockPos(1, 64, 0));
        storage.populate(new BlockPos(0, 64, 1));
        storage.populate(new BlockPos(0, 64, -1));
        for (int n = 0; n < 160; n++) {
            BlockPos origin = n < 4 ? new BlockPos(0, 64, 0)
                : new BlockPos(random.nextInt(180) - 90, random.nextInt(448) - 96, random.nextInt(180) - 90);
            int range = new int[]{48, 0, 16, 49, 1, 48, 112, 63}[n % 8];
            int max = n % 3 == 0 ? 1 : 5;
            double bound = n % 4 == 1 ? 256 : Double.MAX_VALUE;
            storage.visited.clear();
            IronFarmConfig.compactPoiSearch = false;
            var expected = storage.search(origin, range, bound, max, (n & 1) == 0);
            long[] trace = storage.visited.toLongArray();
            storage.visited.clear();
            IronFarmConfig.compactPoiSearch = true;
            assertEquals(expected, storage.search(origin, range, bound, max, (n & 1) == 0), "results " + n);
            assertArrayEquals(trace, storage.visited.toLongArray(), "visits " + n);
        }
    }

    @Test
    void emptySearchVisitsEachSectionOnceAndNestedSearchHasItsOwnQueue() {
        var storage = FarmTestData.create();
        storage.trace = true;
        var outer = PoiSectionQueue.borrow(0, 0, 0, -1, -1, -1, 1, 1, 1);
        assertNotNull(outer);
        assertEquals(0L, outer.next());
        outer.expand(0, 0, 0);
        assertTrue(storage.search(BlockPos.ZERO, 48, Double.MAX_VALUE, 5, true).isEmpty());
        assertEquals(1176, storage.visited.size());
        assertEquals(1176L, storage.visited.longStream().distinct().count());
        for (int i = 0; i < 6; ++i) {
            assertTrue(outer.hasNext());
            outer.next();
        }
        assertFalse(outer.hasNext());
        outer.recycle();
        assertNull(PoiSectionQueue.borrow(0, 0, 0, -8, -8, -8, 8, 8, 8));
        IronFarmConfig.enabled = false;
        assertNull(PoiSectionQueue.borrow(0, 0, 0, -1, -1, -1, 1, 1, 1));
    }

    private static final class Probe implements BehaviorControl<LivingEntity> {
        private final String name;
        private final List<String> log;
        Behavior.Status status = Behavior.Status.STOPPED;
        Runnable start = () -> {};
        Runnable tick = () -> {};
        Probe(String name, List<String> log) { this.name = name; this.log = log; }
        public Behavior.Status getStatus() { return status; }
        public Set<MemoryModuleType<?>> getRequiredMemories() { return Set.of(); }
        public boolean tryStart(ServerLevel level, LivingEntity body, long time) {
            log.add("+" + name);
            status = Behavior.Status.RUNNING;
            start.run();
            return true;
        }
        public void tickOrStop(ServerLevel level, LivingEntity body, long time) {
            log.add("-" + name);
            tick.run();
            status = Behavior.Status.STOPPED;
        }
        public void doStop(ServerLevel level, LivingEntity body, long time) { status = Behavior.Status.STOPPED; }
        public String debugString() { return name; }
    }

    private List<String> simulate(boolean compact) {
        IronFarmConfig.compactBrain = compact;
        ServerLevel level = mock(ServerLevel.class);
        var log = new ArrayList<String>();
        var brain = new Brain<LivingEntity>();
        var core = new Probe("core", log);
        var idle = new Probe("idle", log);
        var panic = new Probe("panic", log);
        var after = new Probe("after", log);
        core.start = () -> brain.setActiveActivityIfPossible(Activity.PANIC);
        core.tick = () -> panic.status = Behavior.Status.STOPPED;
        brain.addActivity(Activity.IDLE, ImmutableList.of(Pair.of(1, idle)), Set.of(), Set.of());
        brain.addActivity(Activity.CORE, ImmutableList.of(Pair.of(0, core)), Set.of(), Set.of());
        brain.addActivity(Activity.PANIC, ImmutableList.of(Pair.of(2, panic)), Set.of(), Set.of());
        brain.tick(level, null);
        // A new registration invalidates the cached order. The running snapshot survives status changes.
        brain.addActivity(Activity.PANIC, ImmutableList.of(Pair.of(2, after)), Set.of(), Set.of());
        brain.tick(level, null);
        brain.removeAllBehaviors();
        brain.tick(level, null);
        return log;
    }

    @Test
    void brainPreservesPriorityActivityChangesRunningSnapshotAndRegistrationUpdates() {
        var baseline = simulate(false);
        assertEquals(List.of("+core", "+panic", "-core", "-panic", "+core", "+panic", "+after", "-core", "-panic", "-after"), baseline);
        assertEquals(baseline, simulate(true));
    }
}
