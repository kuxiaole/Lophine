package fun.bm.lophine.optimizations;

import fun.bm.lophine.config.modules.optimizations.IronFarmConfig;
import io.papermc.paper.configuration.WorldConfiguration;
import java.util.List;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.SpawnUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.AcquirePoi;
import net.minecraft.world.entity.ai.behavior.VillagerGoalPackages;
import net.minecraft.world.entity.ai.behavior.VillagerPanicTrigger;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor;
import net.minecraft.world.entity.ai.util.LandRandomPos;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerData;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.entity.npc.villager.VillagerType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IronFarmTestSuite {
    private final BlockPos bed = new BlockPos(0, 64, 0);
    private final Vec3 position = new Vec3(0.5, 64, 0.5);
    private ServerLevel level;
    private Villager villager;
    private Brain<Villager> brain;
    private Zombie zombie;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        brain = mock(Brain.class);
        villager = mock(Villager.class);
        when(villager.lophine$ironFarm()).thenReturn(new PanicPathRetry());
        when(villager.getBrain()).thenReturn(brain);
        when(villager.getId()).thenReturn(7);
        when(villager.position()).thenReturn(position);
        when(villager.blockPosition()).thenReturn(bed);
        PathNavigation navigation = mock(PathNavigation.class);
        when(villager.getNavigation()).thenReturn(navigation);
        when(navigation.isDone()).thenReturn(true);
        zombie = mock(Zombie.class);
        when(zombie.getId()).thenReturn(20);
        when(zombie.position()).thenReturn(position.add(2, 0, 0));
        when(brain.getMemory(MemoryModuleType.NEAREST_HOSTILE)).thenReturn(Optional.of(zombie));
        when(brain.getMemory(MemoryModuleType.HOME)).thenReturn(Optional.of(GlobalPos.of(Level.OVERWORLD, bed)));
        when(brain.getMemory(MemoryModuleType.LAST_SLEPT)).thenReturn(Optional.of(1L));
    }

    @AfterEach
    void restoreConfig() {
        IronFarmConfig.enabled = true;
        IronFarmConfig.throttleStuckPanic = true;
        IronFarmConfig.retryIntervalTicks = 20;
        IronFarmConfig.stationaryTicks = 100;
        IronFarmConfig.throttleStuckPoi = true;
        IronFarmConfig.poiRetryMaxTicks = 200;
        IronFarmConfig.threatMemoryTicks = 200;
    }

    @Test
    void emptySecondaryPoiSetSkips405ReadsButStillErasesOldMemory() {
        var sensor = new SecondaryPoiSensor() {
            void scan() { super.doTick(level, villager); }
        };
        var type = BuiltInRegistries.VILLAGER_TYPE.getOrThrow(VillagerType.PLAINS);
        var farmer = BuiltInRegistries.VILLAGER_PROFESSION.getOrThrow(VillagerProfession.FARMER);
        var unemployed = BuiltInRegistries.VILLAGER_PROFESSION.getOrThrow(VillagerProfession.NONE);
        when(villager.getVillagerData()).thenReturn(new VillagerData(type, farmer, 1));
        when(level.getBlockState(any(BlockPos.class))).thenAnswer(call ->
            (bed.equals(call.getArgument(0)) ? Blocks.FARMLAND : Blocks.AIR).defaultBlockState());
        sensor.scan();
        verify(level, times(405)).getBlockState(any(BlockPos.class));
        verify(brain).setMemory(MemoryModuleType.SECONDARY_JOB_SITE, List.of(GlobalPos.of(Level.OVERWORLD, bed)));

        clearInvocations(level, brain);
        when(villager.getVillagerData()).thenReturn(new VillagerData(type, unemployed, 1));
        sensor.scan();
        verify(level, never()).getBlockState(any(BlockPos.class));
        verify(brain).eraseMemory(MemoryModuleType.SECONDARY_JOB_SITE);

        // 26.4.1 already skips the empty profession in SecondaryPoiSensor independently of our switch.
        IronFarmConfig.enabled = false;
        sensor.scan();
        verify(level, never()).getBlockState(any(BlockPos.class));
        verify(brain, times(2)).eraseMemory(MemoryModuleType.SECONDARY_JOB_SITE);
        when(villager.getVillagerData()).thenReturn(new VillagerData(type, farmer, 1));
        sensor.scan();
        verify(level, times(405)).getBlockState(any(BlockPos.class));
        verify(brain).setMemory(MemoryModuleType.SECONDARY_JOB_SITE, List.of(GlobalPos.of(Level.OVERWORLD, bed)));
    }

    @Test
    void throttlesBothPanicDestinationsWithoutDelayingTheGolemTrigger() {
        when(brain.getMemoryInternal(MemoryModuleType.WALK_TARGET)).thenReturn(Optional.empty());
        when(brain.getMemoryInternal(MemoryModuleType.NEAREST_HOSTILE)).thenReturn(Optional.of(zombie));
        when(level.isVillage(bed)).thenReturn(true);
        var panic = VillagerGoalPackages.getPanicPackage(0.5F);
        var escape = panic.get(1).getSecond();
        var stroll = panic.get(3).getSecond();
        var summon = new VillagerPanicTrigger() {
            void run(long tick) { super.tick(level, villager, tick); }
        };
        assertTrue(escape.getRequiredMemories().contains(MemoryModuleType.NEAREST_HOSTILE));
        assertTrue(stroll.getRequiredMemories().contains(MemoryModuleType.WALK_TARGET));
        Vec3 threat = zombie.position();
        // No candidate is reachable. Every allowed attempt exhausts all ten random candidates.
        try (var positions = mockStatic(LandRandomPos.class)) {
            for (long tick = 1000; tick < 1200; tick++) {
                if (tick == 1100) {
                    positions.verify(() -> LandRandomPos.getPosAway(villager, 16, 7, threat), times(1000));
                    positions.verify(() -> LandRandomPos.getPos(villager, 2, 2), times(100));
                    positions.clearInvocations();
                }
                boolean expected = tick < 1100 || tick % 20 == 7;
                assertEquals(expected, escape.tryStart(level, villager, tick));
                assertEquals(expected, stroll.tryStart(level, villager, tick));
                escape.tickOrStop(level, villager, tick);
                stroll.tickOrStop(level, villager, tick);
                summon.run(tick);
            }
            positions.verify(() -> LandRandomPos.getPosAway(villager, 16, 7, threat), times(50));
            positions.verify(() -> LandRandomPos.getPos(villager, 2, 2), times(5));
        }
        verify(villager).spawnGolemIfNeeded(level, 1000L, 3);
        verify(villager).spawnGolemIfNeeded(level, 1100L, 3);
        verify(villager, times(2)).spawnGolemIfNeeded(any(), anyLong(), anyInt());
    }

    private PanicPathRetry stuck() {
        PanicPathRetry retry = new PanicPathRetry();
        for (long tick = 1000; tick < 1100; tick++) {
            assertTrue(retry.trigger(level, villager, tick));
        }
        assertFalse(retry.trigger(level, villager, 1100));
        return retry;
    }

    @Test
    void movementChangedThreatDamageAndGapsResetTheWait() {
        var retry = stuck();
        when(villager.position()).thenReturn(position.add(0.251, 0, 0));
        assertTrue(retry.trigger(level, villager, 1101));
        assertTrue(retry.trigger(level, villager, 1102));
        retry = stuck();
        when(zombie.getId()).thenReturn(21);
        assertTrue(retry.trigger(level, villager, 1101));
        retry = stuck();
        assertTrue(retry.trigger(level, villager, 1102));
        retry = stuck();
        when(brain.hasMemoryValue(MemoryModuleType.HURT_BY_ENTITY)).thenReturn(true);
        assertTrue(retry.trigger(level, villager, 1101));
        when(brain.hasMemoryValue(MemoryModuleType.HURT_BY_ENTITY)).thenReturn(false);
        assertTrue(retry.trigger(level, villager, 1102));
    }

    @Test
    void leavesExistingNavigationAloneAndRequiresRepeatedIdleAttempts() {
        var retry = new PanicPathRetry();
        when(brain.hasMemoryValue(MemoryModuleType.WALK_TARGET)).thenReturn(true);
        for (int i = 1000; i < 1100; i++) assertTrue(retry.trigger(level, villager, i));
        when(brain.hasMemoryValue(MemoryModuleType.WALK_TARGET)).thenReturn(false);
        for (int i = 1100; i < 1103; i++) assertTrue(retry.trigger(level, villager, i));
        assertFalse(retry.trigger(level, villager, 1103));
        when(brain.hasMemoryValue(MemoryModuleType.PATH)).thenReturn(true);
        assertTrue(retry.trigger(level, villager, 1104));
        when(brain.hasMemoryValue(MemoryModuleType.PATH)).thenReturn(false);
        when(villager.getNavigation().isDone()).thenReturn(false);
        assertTrue(retry.trigger(level, villager, 1105));
        verify(brain, never()).eraseMemory(any());
    }

    @Test
    void requiresAnAwakeAdultNearARecentlyUsedBedAndAZombie() {
        var retry = stuck();
        when(villager.isSleeping()).thenReturn(true);
        assertTrue(retry.trigger(level, villager, 1101));
        when(villager.isSleeping()).thenReturn(false);
        when(villager.isBaby()).thenReturn(true);
        for (int i = 1200; i < 1320; i++) assertTrue(retry.trigger(level, villager, i));
        when(villager.isBaby()).thenReturn(false);
        when(brain.getMemory(MemoryModuleType.HOME)).thenReturn(Optional.of(GlobalPos.of(Level.OVERWORLD, bed.above(5))));
        for (int i = 1320; i < 1440; i++) assertTrue(retry.trigger(level, villager, i));
        when(brain.getMemory(MemoryModuleType.HOME)).thenReturn(Optional.of(GlobalPos.of(Level.OVERWORLD, bed)));
        for (int i = 24001; i < 24121; i++) assertTrue(retry.trigger(level, villager, i));
        when(brain.getMemory(MemoryModuleType.LAST_SLEPT)).thenReturn(Optional.of(24000L));
        when(brain.getMemory(MemoryModuleType.NEAREST_HOSTILE)).thenReturn(Optional.empty());
        for (int i = 24121; i < 24241; i++) assertTrue(retry.trigger(level, villager, i));
    }

    @Test
    void switchesRestoreFullRateAndResetTheWait() {
        var retry = stuck();
        IronFarmConfig.throttleStuckPanic = false;
        assertTrue(retry.trigger(level, villager, 1101));
        IronFarmConfig.throttleStuckPanic = true;
        assertTrue(retry.trigger(level, villager, 1102));
        retry = stuck();
        IronFarmConfig.retryIntervalTicks = 1;
        assertTrue(retry.trigger(level, villager, 1101));
        IronFarmConfig.retryIntervalTicks = 20;
        retry = stuck();
        IronFarmConfig.enabled = false;
        assertTrue(retry.trigger(level, villager, 1101));
    }

    @Test
    void returningPillagerReleasesFirstEscapeAndKeepsIndependentPoiCooldowns() {
        var rider = mock(Pillager.class);
        when(rider.getId()).thenReturn(51);
        var state = villager.lophine$ironFarm();
        when(brain.getMemory(MemoryModuleType.NEAREST_HOSTILE)).thenReturn(Optional.of(rider));
        for (long tick = 1000; tick < 1100; tick++) {
            if (tick == 1030) when(brain.getMemory(MemoryModuleType.NEAREST_HOSTILE)).thenReturn(Optional.empty());
            state.observe(level, villager, tick);
            if (tick < 1030) assertTrue(state.trigger(level, villager, tick));
        }
        when(brain.getMemory(MemoryModuleType.NEAREST_HOSTILE)).thenReturn(Optional.of(rider));
        state.observe(level, villager, 1100);
        assertTrue(state.trigger(level, villager, 1100));
        state.result(true, 1100, 7, false);
        assertFalse(state.postpone(true, 1100));
        assertFalse(state.trigger(level, villager, 1101));
        for (long tick = 1102; tick <= 1130; ++tick) state.observe(level, villager, tick);
        state.result(true, 1130, 7, false);
        assertTrue(state.postpone(true, 1130));
        assertFalse(state.postpone(false, 1130));
        IronFarmConfig.throttleStuckPanic = false;
        assertTrue(state.trigger(level, villager, 1130));
        assertTrue(state.postpone(true, 1130));
        state.result(true, 1130, 7, true);
        assertFalse(state.postpone(true, 1130));
    }

    @Test
    void longAbsenceMovementAndTradingCancelBackoff() {
        var retry = stuck();
        when(brain.getMemory(MemoryModuleType.NEAREST_HOSTILE)).thenReturn(Optional.empty());
        IronFarmConfig.threatMemoryTicks = 10;
        for (long tick = 1101; tick <= 1110; tick++) retry.observe(level, villager, tick);
        retry.result(false, 1110, 7, false);
        retry.result(false, 1110, 7, false);
        assertTrue(retry.postpone(false, 1110));
        retry.observe(level, villager, 1111);
        assertFalse(retry.postpone(false, 1111));
        when(brain.getMemory(MemoryModuleType.NEAREST_HOSTILE)).thenReturn(Optional.of(zombie));
        retry = stuck();
        retry.result(true, 1100, 7, false);
        retry.result(true, 1100, 7, false);
        when(villager.position()).thenReturn(position.add(0.26, 0, 0));
        retry.observe(level, villager, 1101);
        assertFalse(retry.postpone(true, 1101));
        retry = stuck();
        retry.result(false, 1100, 7, false);
        retry.result(false, 1100, 7, false);
        when(villager.isTrading()).thenReturn(true);
        retry.observe(level, villager, 1101);
        assertFalse(retry.postpone(false, 1101));
    }

    @Test
    void aSingleBriefPassDoesNotClassifyAnOtherwiseQuietVillage() {
        var state = villager.lophine$ironFarm();
        state.observe(level, villager, 1000);
        when(brain.getMemory(MemoryModuleType.NEAREST_HOSTILE)).thenReturn(Optional.empty());
        for (int tick = 1001; tick <= 1200; tick++) {
            state.observe(level, villager, tick);
            state.result(true, tick, 7, false);
            assertFalse(state.postpone(true, tick));
        }
    }

    @Test
    void failedSearchDelayGrowsWithinLimitAndAReachableTargetClearsIt() {
        var retry = stuck();
        int[] waits = {0, 51, 91, 171, 192, 192, 192};
        long now = 1100;
        for (int wait : waits) {
            retry.result(true, now, 7, false);
            long deadline = now + wait;
            for (; now < deadline; ++now) {
                assertTrue(retry.postpone(true, now));
                assertFalse(retry.postpone(false, now));
                retry.observe(level, villager, now + 1);
            }
            assertFalse(retry.postpone(true, now));
            if (wait == 0) {
                for (int i = 0; i < 30; ++i) retry.observe(level, villager, ++now);
            }
        }
        retry.result(true, now, 7, true);
        retry.result(true, now, 7, false);
        assertFalse(retry.postpone(true, now));
    }

    @Test
    void interactionSleepAndChangesOfBedReleaseTheAdditionalWait() {
        var retry = stuck();
        retry.result(true, 1100, 7, false);
        retry.result(true, 1100, 7, false);
        assertTrue(retry.postpone(true, 1100));
        retry.reset();
        assertFalse(retry.postpone(true, 1100));
        retry = stuck();
        retry.result(true, 1100, 7, false);
        retry.result(true, 1100, 7, false);
        when(brain.getMemory(MemoryModuleType.HOME)).thenReturn(Optional.of(GlobalPos.of(Level.OVERWORLD, bed.east())));
        retry.observe(level, villager, 1101);
        assertFalse(retry.postpone(true, 1101));
        retry = stuck();
        retry.result(false, 1100, 7, false);
        retry.result(false, 1100, 7, false);
        when(villager.isSleeping()).thenReturn(true);
        retry.observe(level, villager, 1101);
        assertFalse(retry.postpone(false, 1101));
    }

    @Test
    void realAcquisitionBehaviorDelaysOnlyJobAndMeetingButNeverHome() {
        var config = mock(WorldConfiguration.class);
        config.entities = mock(WorldConfiguration.Entities.class);
        config.entities.behavior = config.entities.new Behavior();
        when(level.paperConfig()).thenReturn(config);
        var random = mock(RandomSource.class);
        when(level.getRandom()).thenReturn(random);
        var state = villager.lophine$ironFarm();
        var job = AcquirePoi.create(p -> true, MemoryModuleType.JOB_SITE, MemoryModuleType.POTENTIAL_JOB_SITE, true, Optional.empty(), (l,p) -> true);
        var meeting = AcquirePoi.create(p -> true, MemoryModuleType.MEETING_POINT, true, Optional.empty());
        var home = AcquirePoi.create(p -> true, MemoryModuleType.HOME, false, Optional.empty());
        // Empty registered memories force each behavior to try its search when due.
        when(brain.getMemoryInternal(MemoryModuleType.JOB_SITE)).thenReturn(Optional.empty());
        when(brain.getMemoryInternal(MemoryModuleType.POTENTIAL_JOB_SITE)).thenReturn(Optional.empty());
        when(brain.getMemoryInternal(MemoryModuleType.MEETING_POINT)).thenReturn(Optional.empty());
        when(brain.getMemoryInternal(MemoryModuleType.HOME)).thenReturn(Optional.empty());
        long[] clock = {1000};
        when(level.getGameTime()).thenAnswer(call -> clock[0]);
        int homes = 0, jobs = 0, meetings = 0;
        try (var poi = mockStatic(ca.spottedleaf.moonrise.patches.poi_lookup.PoiAccess.class)) {
            for (; clock[0] <= 2100; ++clock[0]) {
                long now = clock[0];
                if (now == 2000) IronFarmConfig.throttleStuckPoi = false;
                state.observe(level, villager, now);
                boolean a = job.tryStart(level, villager, now);
                boolean b = meeting.tryStart(level, villager, now);
                boolean c = home.tryStart(level, villager, now);
                if (now < 2000) {
                    if (a) jobs++;
                    if (b) meetings++;
                    if (c) homes++;
                } else if (now >= 2020) {
                    assertEquals(a, b);
                }
                job.doStop(level, villager, now);
                meeting.doStop(level, villager, now);
                home.doStop(level, villager, now);
            }
        }
        assertEquals(50, homes);
        assertTrue(jobs >= 10 && jobs < 20, "job searches " + jobs);
        assertTrue(meetings >= 10 && meetings < 20, "meeting searches " + meetings);
    }

    @Test
    void countsOnlyWillingVillagersAndNotifiesTheFullGroupOnSuccess() {
        // Carpet checks the entity's own level and type before observing golem spawns.
        when(villager.level()).thenReturn(level);
        doReturn(EntityTypes.VILLAGER).when(villager).getType();
        Villager unwilling = mock(Villager.class);
        Villager second = mock(Villager.class);
        Villager third = mock(Villager.class);
        Villager extra = mock(Villager.class);
        var nearby = List.of(villager, unwilling, second, third, extra);
        for (var other : nearby) {
            if (other != villager) doReturn(mock(Brain.class)).when(other).getBrain();
            when(other.wantsToSpawnGolem(1000L)).thenReturn(other != unwilling);
        }
        when(villager.getBoundingBox()).thenReturn(new AABB(bed));
        when(level.getEntitiesOfClass(eq(Villager.class), any(AABB.class))).thenReturn(nearby);
        doCallRealMethod().when(villager).spawnGolemIfNeeded(eq(level), eq(1000L), anyInt());
        var golem = mock(IronGolem.class);
        try (var spawn = mockStatic(SpawnUtil.class)) {
            spawn.when(() -> SpawnUtil.trySpawnMob(eq(EntityTypes.IRON_GOLEM), eq(EntitySpawnReason.MOB_SUMMONED),
                same(level), eq(bed), eq(10), eq(8), eq(6), same(SpawnUtil.Strategy.LEGACY_IRON_GOLEM),
                eq(false), eq(CreatureSpawnEvent.SpawnReason.VILLAGE_DEFENSE), any(Runnable.class)))
                .thenReturn(Optional.of(golem));
            villager.spawnGolemIfNeeded(level, 1000L, 5);
            spawn.verifyNoInteractions();
            clearInvocations(extra);
            villager.spawnGolemIfNeeded(level, 1000L, 3);
            verify(extra, never()).wantsToSpawnGolem(1000L);
            for (var other : nearby) {
                verify(other.getBrain()).setMemoryWithExpiry(MemoryModuleType.GOLEM_DETECTED_RECENTLY, true, 599L);
            }
        }
    }
}
