package fun.bm.lophine.optimizations;

import com.sun.management.ThreadMXBean;
import fun.bm.lophine.config.modules.optimizations.IronFarmConfig;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.function.IntToLongFunction;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.VillagerGoalPackages;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import static org.mockito.Mockito.*;

/** Run separately from JUnit. Synthetic component comparison, not a server tick or a yield test. */
public final class IronFarmBenchmark {
    private static final ThreadMXBean ALLOC = (ThreadMXBean)ManagementFactory.getThreadMXBean();
    private static volatile long sink;
    private static final int ROUNDS = 9;

    private static void compare(String name, int count, IntToLongFunction original, IntToLongFunction compact) {
        var times = new double[2][ROUNDS];
        var bytes = new double[2][ROUNDS];
        for (int r = -5; r < ROUNDS; r++) {
            long check = 0;
            for (int side = 0; side < 2; side++) {
                int which = (side + r) & 1;
                IntToLongFunction op = which == 0 ? original : compact;
                IronFarmConfig.compactPoiSearch = which == 1;
                long total = 0;
                long before = ALLOC.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                for (int i = 0; i < count; i++) total += op.applyAsLong(i);
                long elapsed = System.nanoTime() - start;
                long allocated = ALLOC.getCurrentThreadAllocatedBytes() - before;
                sink = total;
                if (side == 1 && check != total) throw new AssertionError("Different checksums for " + name);
                check = total;
                if (r >= 0) {
                    times[which][r] = (double)elapsed / count;
                    bytes[which][r] = (double)allocated / count;
                }
            }
        }
        for (int i = 0; i < 2; i++) {
            Arrays.sort(times[i]);
            Arrays.sort(bytes[i]);
        }
        int middle = ROUNDS / 2;
        System.out.printf(Locale.ROOT, "FARM %s n=%d old_ns=%.2f new_ns=%.2f old_bytes=%.0f new_bytes=%.0f saved=%.2f%%%n",
            name, count, times[0][middle], times[1][middle], bytes[0][middle], bytes[1][middle],
            (1 - times[1][middle] / times[0][middle]) * 100);
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var storage = FarmTestData.create();
        BlockPos[] origins = new BlockPos[64];
        for (int i = 0; i < origins.length; i++) origins[i] = new BlockPos((i & 7) - 4, 64 + (i & 15), (i >> 3) - 4);
        IntToLongFunction lookup = i -> {
            long hash = 0;
            var records = storage.search(origins[i & 63], 48, Double.MAX_VALUE, 5, true);
            for (var record : records) hash = hash * 31 + record.getPos().asLong();
            return hash + records.size();
        };
        compare("empty", 500, lookup, lookup);
        for (int i = 0; i < 4; i++) storage.populate(new BlockPos(i * 9 - 17, 60 + i, i * 5 + 1));
        compare("sparse", 500, lookup, lookup);
        for (int x = -24; x <= 24; x += 4) {
            for (int z = -24; z <= 24; z += 4) storage.populate(new BlockPos(x, 70, z));
        }
        compare("nearby", 1200, lookup, lookup);
        var schedule = new Schedule();
        compare("traversal", 20000, schedule::baseline, schedule::compact);
        simulate();
    }

    /** Same priority, map, activity and set traversal as Brain with cheap deterministic callbacks. */
    private static final class Schedule {
        final Map<Integer, Map<Activity, Set<BehaviorControl<? super LivingEntity>>>> groups = new TreeMap<>();
        final Set<Activity> active = new ObjectOpenHashSet<>(List.of(Activity.CORE, Activity.PANIC));
        final BrainBehaviorIndex<LivingEntity> index;
        long checksum;
        int number;
        Schedule() {
            var profession = BuiltInRegistries.VILLAGER_PROFESSION.getOrThrow(VillagerProfession.NONE);
            add(Activity.WORK, VillagerGoalPackages.getWorkPackage(profession, 0.5F));
            add(Activity.CORE, VillagerGoalPackages.getCorePackage(profession, 0.5F));
            add(Activity.MEET, VillagerGoalPackages.getMeetPackage(0.5F));
            add(Activity.REST, VillagerGoalPackages.getRestPackage(0.5F));
            add(Activity.IDLE, VillagerGoalPackages.getIdlePackage(0.5F));
            add(Activity.PANIC, VillagerGoalPackages.getPanicPackage(0.5F));
            add(Activity.PRE_RAID, VillagerGoalPackages.getPreRaidPackage(0.5F));
            add(Activity.RAID, VillagerGoalPackages.getRaidPackage(0.5F));
            add(Activity.HIDE, VillagerGoalPackages.getHidePackage(0.5F));
            index = new BrainBehaviorIndex<>(groups);
            System.out.println("FARM behaviors=" + number + " groups=" + groups.values().stream().mapToInt(Map::size).sum());
        }
        void add(Activity activity, List<? extends com.mojang.datafixers.util.Pair<Integer, ?>> entries) {
            for (var entry : entries) {
                groups.computeIfAbsent(entry.getFirst(), k -> new HashMap<>())
                    .computeIfAbsent(activity, k -> new LinkedHashSet<>()).add(new Probe(number++));
            }
        }
        long baseline(int time) {
            checksum = 1;
            for (var group : groups.values()) {
                for (var e : group.entrySet()) {
                    if (active.contains(e.getKey())) {
                        for (var b : e.getValue()) if (b.getStatus() == Behavior.Status.STOPPED) b.tryStart(null, null, time);
                    }
                }
            }
            var running = new ObjectArrayList<BehaviorControl<? super LivingEntity>>();
            for (var group : groups.values()) {
                for (var set : group.values()) {
                    for (var b : set) if (b.getStatus() == Behavior.Status.RUNNING) running.add(b);
                }
            }
            for (var b : running) b.tickOrStop(null, null, time);
            return checksum;
        }
        long compact(int time) {
            checksum = 1;
            index.start(active, null, null, time);
            index.tickRunning(null, null, time);
            return checksum;
        }
        final class Probe implements BehaviorControl<LivingEntity> {
            final int id;
            Probe(int id) { this.id = id; }
            public Behavior.Status getStatus() { return (id % 9 == 0) ? Behavior.Status.RUNNING : Behavior.Status.STOPPED; }
            public Set<MemoryModuleType<?>> getRequiredMemories() { return Set.of(); }
            public boolean tryStart(ServerLevel l, LivingEntity v, long t) { checksum = checksum * 31 + id + t; return false; }
            public void tickOrStop(ServerLevel l, LivingEntity v, long t) { checksum = checksum * 31 + id - t; }
            public void doStop(ServerLevel l, LivingEntity v, long t) {}
            public String debugString() { return "probe"; }
        }
    }

    @SuppressWarnings("unchecked")
    private static void simulate() {
        ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        Villager villager = mock(Villager.class, withSettings().stubOnly());
        var pillager = mock(Pillager.class, withSettings().stubOnly());
        Brain<Villager> brain = mock(Brain.class, withSettings().stubOnly());
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(villager.getBrain()).thenReturn(brain);
        when(villager.blockPosition()).thenReturn(BlockPos.ZERO);
        when(villager.position()).thenReturn(Vec3.ZERO);
        when(brain.getMemory(MemoryModuleType.HOME)).thenReturn(Optional.of(GlobalPos.of(Level.OVERWORLD, BlockPos.ZERO)));
        when(brain.getMemory(MemoryModuleType.LAST_SLEPT)).thenReturn(Optional.of(1L));
        int[] tick = {0};
        when(brain.getMemory(MemoryModuleType.NEAREST_HOSTILE)).thenAnswer(call ->
            tick[0] % 100 < 30 ? Optional.of(pillager) : Optional.empty());
        int[] total = new int[2];
        for (int id = 0; id < 20; id++) {
            var state = new PanicPathRetry();
            int[][] due = new int[2][2];
            Random[][] random = {{new Random(73 + id), new Random(175 + id)}, {new Random(73 + id), new Random(175 + id)}};
            for (int k = 0; k < 2; k++) for (int m = 0; m < 2; m++) due[m][k] = random[m][k].nextInt(20);
            for (int t = 0; t < 2400; t++) {
                tick[0] = t;
                long now = t + 1000;
                state.observe(level, villager, now);
                for (int key = 0; key < 2; key++) {
                    for (int model = 0; model < 2; model++) {
                        if (t < due[model][key] || (model == 1 && state.postpone(key == 0, now))) continue;
                        total[model]++;
                        due[model][key] = t + 20 + random[model][key].nextInt(20);
                        if (model == 1) state.result(key == 0, now, id, false);
                    }
                }
            }
        }
        System.out.printf(Locale.ROOT, "FARM failed_retries old=%d new=%d saved=%.2f%%%n",
            total[0], total[1], 100.0 * (1.0 - (double)total[1] / total[0]));
    }
}
