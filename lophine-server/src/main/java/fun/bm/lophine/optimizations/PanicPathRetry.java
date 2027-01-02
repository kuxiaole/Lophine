package fun.bm.lophine.optimizations;

import fun.bm.lophine.config.modules.optimizations.IronFarmConfig;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Per-villager observation. No entity references, world scans or writes to vanilla memory. */
public final class PanicPathRetry {
    private static final int MIN_ATTEMPTS = 3;
    private static final double MAX_DRIFT_SQR = 0.25 * 0.25;
    private @Nullable Vec3 anchor;
    private @Nullable GlobalPos bed;
    private int threatId;
    private long stationarySince, lastThreat, lastTick = Long.MIN_VALUE, lastDecision = Long.MIN_VALUE;
    private int attempts;
    private boolean visible, returning, repeated, qualified, allow;
    private final Retry job = new Retry();
    private final Retry meeting = new Retry();

    public void reset() {
        anchor = null;
        bed = null;
        qualified = repeated = visible = false;
        attempts = 0;
        lastDecision = Long.MIN_VALUE;
        job.reset();
        meeting.reset();
    }

    /** Called after sensing, including while a minecart is out of sight. */
    public void observe(ServerLevel level, Villager villager, long now) {
        if (anchor != null && lastTick + 1 != now) reset();
        lastTick = now;
        if (!IronFarmConfig.enabled || (!IronFarmConfig.throttleStuckPanic && !IronFarmConfig.throttleStuckPoi)) {
            if (anchor != null) reset();
            return;
        }
        Brain<Villager> brain = villager.getBrain();
        LivingEntity threat = brain.getMemory(MemoryModuleType.NEAREST_HOSTILE).orElse(null);
        if (threat == null && anchor == null) return;
        if ((threat != null && !(threat instanceof Zombie) && !(threat instanceof Pillager))
                || villager.isBaby() || villager.isSleeping() || villager.isTrading() || villager.isPassenger()
                || villager.hurtTime > 0 || brain.hasMemoryValue(MemoryModuleType.HURT_BY)
                || brain.hasMemoryValue(MemoryModuleType.HURT_BY_ENTITY)) {
            reset();
            return;
        }
        GlobalPos home = brain.getMemory(MemoryModuleType.HOME).orElse(null);
        Long slept = brain.getMemory(MemoryModuleType.LAST_SLEPT).orElse(null);
        if (home == null || home.dimension() != level.dimension() || !home.pos().closerThan(villager.blockPosition(), 5.0)
                || slept == null || now < slept || now - slept >= 24000L) {
            reset();
            return;
        }
        Vec3 position = villager.position();
        if (anchor != null && (!home.equals(bed) || anchor.distanceToSqr(position) > MAX_DRIFT_SQR
                || (threat == null && now - lastThreat > Math.clamp(IronFarmConfig.threatMemoryTicks, 0, 600)))) {
            reset();
        }
        if (anchor == null) {
            if (threat == null) return;
            anchor = position;
            bed = home;
            stationarySince = now;
        }

        returning = threat != null && (!visible || threatId != threat.getId());
        if (returning && now != stationarySince) repeated = true;
        visible = threat != null;
        if (visible) {
            lastThreat = now;
            threatId = threat.getId();
        }
        // A single short glimpse must not qualify a villager after the threat has gone.
        qualified = now - stationarySince >= Math.max(20, IronFarmConfig.stationaryTicks)
            && (visible || repeated || qualified);
        if (!qualified || !IronFarmConfig.throttleStuckPoi) {
            job.reset();
            meeting.reset();
        }
    }

    /** Both panic behaviors get the same decision. Never interrupt navigation or suppress the first response. */
    public boolean trigger(ServerLevel level, Villager villager, long now) {
        if (lastTick != now) observe(level, villager, now);
        if (!IronFarmConfig.enabled || !IronFarmConfig.throttleStuckPanic || IronFarmConfig.retryIntervalTicks <= 1) {
            attempts = 0;
            lastDecision = Long.MIN_VALUE;
            return true;
        }
        if (!visible) return true;
        if (lastDecision == now) return allow;
        lastDecision = now;
        allow = true;
        var brain = villager.getBrain();
        if (brain.hasMemoryValue(MemoryModuleType.WALK_TARGET) || brain.hasMemoryValue(MemoryModuleType.PATH)
                || !villager.getNavigation().isDone()) return true;
        if (attempts < MIN_ATTEMPTS) {
            attempts++;
        } else if (qualified && !returning) {
            int interval = Math.clamp(IronFarmConfig.retryIntervalTicks, 1, 100);
            allow = Math.floorMod(now, interval) == Math.floorMod(villager.getId(), interval);
        }
        return allow;
    }

    /** Only called for job and meeting memories, after vanilla's own cooldown is due. */
    public boolean postpone(boolean jobSite, long now) {
        return qualified && lastTick == now && IronFarmConfig.enabled && IronFarmConfig.throttleStuckPoi
            && now < (jobSite ? job : meeting).until;
    }

    public void result(boolean jobSite, long now, int id, boolean reachable) {
        Retry retry = jobSite ? job : meeting;
        if (reachable || !qualified || lastTick != now || !IronFarmConfig.enabled || !IronFarmConfig.throttleStuckPoi) {
            retry.reset();
        } else {
            retry.failed(now, id, jobSite);
        }
    }

    private static final class Retry {
        private int failures;
        private long until;

        void reset() {
            failures = 0;
            until = 0L;
        }

        void failed(long now, int id, boolean jobSite) {
            if (failures < 6) ++failures;
            if (failures == 1) return;
            int limit = Math.clamp(IronFarmConfig.poiRetryMaxTicks, 40, 600);
            int interval = Math.min(limit, 40 << (failures - 2));
            // Different phases for the two targets. No draw from the world's random source.
            int jitter = Math.floorMod(id * 13 + (jobSite ? 0 : 7), 20);
            until = now + Math.min(limit - 19, interval) + jitter;
        }
    }
}
