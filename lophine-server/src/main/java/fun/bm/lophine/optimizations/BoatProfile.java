package fun.bm.lophine.optimizations;

import ca.spottedleaf.leafprofiler.RegionizedProfiler.Handle;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import org.jspecify.annotations.Nullable;

import static ca.spottedleaf.leafprofiler.LProfilerRegistry.GLOBAL_REGISTRY;

/** Nested timers only during a region profile. Rotate through boats rather than timing a whole tick at once. */
public final class BoatProfile implements AutoCloseable {
    private static final int SAMPLE = GLOBAL_REGISTRY.getOrCreateTimer("Boat sample 1 in 16");
    private static final int BUILD_26 = GLOBAL_REGISTRY.getOrCreateCounter("Boat V2.6 samples");
    public static final int PASSIVE = GLOBAL_REGISTRY.getOrCreateCounter("Boat V2.6 passive passes");
    public static final int GRID = GLOBAL_REGISTRY.getOrCreateCounter("Boat V2.6 water grid uses");
    // Event counts are exact for the profiled region. Never sample these 1 in 16.
    private static final int ATTEMPTS = GLOBAL_REGISTRY.getOrCreateCounter("Boat V2.6 mob pickup attempts");
    private static final int MOUNTS = GLOBAL_REGISTRY.getOrCreateCounter("Boat V2.6 mob pickups");
    private static final int REQUESTS = GLOBAL_REGISTRY.getOrCreateCounter("Portal V2.6 mob requests");
    private static final int ARRIVALS = GLOBAL_REGISTRY.getOrCreateCounter("Portal V2.6 mob arrivals");
    private static final int STATUS = GLOBAL_REGISTRY.getOrCreateTimer("Boat status");
    public static final int BASE = GLOBAL_REGISTRY.getOrCreateTimer("Boat base tick");
    public static final int MOTION = GLOBAL_REGISTRY.getOrCreateTimer("Boat motion");
    public static final int EVENTS = GLOBAL_REGISTRY.getOrCreateTimer("Boat vehicle events");
    public static final int EFFECTS = GLOBAL_REGISTRY.getOrCreateTimer("Boat block effects and paddles");
    public static final int PICKUP = GLOBAL_REGISTRY.getOrCreateTimer("Boat pickup and pushing");

    public static final int HIT = GLOBAL_REGISTRY.getOrCreateCounter("Boat cache hit");
    public static final int REFRESH = GLOBAL_REGISTRY.getOrCreateCounter("Boat cache refresh attempt");
    public static final int UNCACHEABLE = GLOBAL_REGISTRY.getOrCreateCounter("Boat uncacheable ground");
    public static final int BYPASS = GLOBAL_REGISTRY.getOrCreateCounter("Boat cache bypass");
    public static final int WET = GLOBAL_REGISTRY.getOrCreateCounter("Boat in water");
    public static final int OCCUPIED = GLOBAL_REGISTRY.getOrCreateCounter("Boat occupied");
    public static final int MOVING = GLOBAL_REGISTRY.getOrCreateCounter("Boat nonzero velocity");
    public static final int STILL_WATER = GLOBAL_REGISTRY.getOrCreateCounter("Boat stationary in dense water");
    public static final int SUPPORTED = GLOBAL_REGISTRY.getOrCreateCounter("Boat gravity shortcut");

    public static void tryMount(AbstractBoat boat, Entity rider) {
        Handle handle = rider instanceof Mob ? TickRegionScheduler.getProfiler() : null;
        boolean count = handle != null && handle != Handle.NO_OP_HANDLE;
        if (count) handle.addCounter(ATTEMPTS, 1);
        if (rider.startRiding(boat) && count && rider.getVehicle() == boat && boat.hasPassenger(rider)) {
            handle.addCounter(MOUNTS, 1);
        }
    }

    public static void portalRequest(Entity root) {
        if (root instanceof Mob) event(REQUESTS, 1);
    }

    public static void portalArrival(Entity root, ServerLevel destination) {
        if (root instanceof Mob && root.valid && !root.isRemoved() && root.level() == destination) event(ARRIVALS, 1);
    }

    static void event(int id, int count) {
        Handle handle = TickRegionScheduler.getProfiler();
        if (handle != null && handle != Handle.NO_OP_HANDLE) handle.addCounter(id, count);
    }

    private final Handle handle;
    private int phase = STATUS;

    public static @Nullable BoatProfile begin(int entityId, int tick) {
        if (((entityId + tick) & 15) != 0) return null;
        Handle handle = TickRegionScheduler.getProfiler();
        return handle == Handle.NO_OP_HANDLE || handle == null ? null : new BoatProfile(handle);
    }

    private BoatProfile(Handle handle) {
        this.handle = handle;
        handle.startTimer(SAMPLE);
        handle.addCounter(BUILD_26, 1L);
        handle.startTimer(STATUS);
    }

    public void phase(int next) {
        handle.stopTimer(phase);
        phase = next;
        handle.startTimer(phase);
    }

    public void count(int id) {
        handle.addCounter(id, 1L);
    }

    @Override
    public void close() {
        handle.stopTimer(phase);
        handle.stopTimer(SAMPLE);
    }
}
