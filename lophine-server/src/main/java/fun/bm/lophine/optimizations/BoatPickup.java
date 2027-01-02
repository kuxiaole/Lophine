package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.phys.AABB;

/** Scratch space owned by the boat. The live entity list is queried afresh on every call. */
public final class BoatPickup {
    private final ArrayList<Entity> results = new ArrayList<>(2);
    private AABB hull, query;
    private int chunkX, chunkZ;
    private boolean single, busy;

    public boolean busy() {
        return busy;
    }

    public List<Entity> find(ServerLevel level, AbstractBoat boat) {
        busy = true;
        AABB box = bounds(boat.getBoundingBox());
        Predicate<Entity> selector = EntitySelector.pushableBy(boat);
        // A fresh list was faster on the multi-chunk path. Let the level own its
        // region ordering, thread assertion and platform hooks in that case.
        if (!single) return level.getEntities(boat, box, selector);
        TickThread.ensureTickThread(level, box, "Cannot getEntities asynchronously");
        Profiler.get().incrementCounter("getEntities");
        collectSingle(level.moonrise$getEntityLookup(), boat, selector);
        PlatformHooks.get().addToGetEntities(level, boat, box, selector, results);
        return results;
    }

    AABB bounds(AABB box) {
        if (!box.equals(hull)) {
            hull = box;
            query = box.inflate(0.2F, -0.01F, 0.2F);
            // The same two-block padding as EntityLookup.getEntities, including for negative x/z.
            chunkX = (Mth.floor(query.minX) - 2) >> 4;
            chunkZ = (Mth.floor(query.minZ) - 2) >> 4;
            single = chunkX == (Mth.floor(query.maxX) + 2) >> 4 && chunkZ == (Mth.floor(query.maxZ) + 2) >> 4;
        }
        return query;
    }

    boolean singleChunk() {
        return single;
    }

    List<Entity> collectSingle(EntityLookup lookup, Entity except, Predicate<Entity> selector) {
        var chunk = lookup.getChunk(chunkX, chunkZ);
        if (chunk != null && chunk.status.isOrAfter(FullChunkStatus.FULL)) {
            chunk.getEntities(except, query, results, selector);
        }
        return results;
    }

    public void release() {
        if (!results.isEmpty()) results.clear();
        busy = false;
    }
}
