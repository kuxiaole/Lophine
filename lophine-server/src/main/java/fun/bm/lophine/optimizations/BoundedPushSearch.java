package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.util.TickThread;
import fun.bm.lophine.config.modules.optimizations.BoundedPushSearchConfig;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

public final class BoundedPushSearch {
    private BoundedPushSearch() {}

    public static int limit(int collisions, int cramming, boolean vanillaLike) {
        // The original code also uses non-emptiness when decrementing the collision counter.
        return !BoundedPushSearchConfig.enabled || vanillaLike
                ? Integer.MAX_VALUE : Math.max(1, Math.max(collisions, cramming));
    }

    public static List<Entity> find(Entity pusher, int limit, boolean skipPassengers) {
        Level level = pusher.level();
        AABB box = pusher.getBoundingBox();
        if (limit == Integer.MAX_VALUE && !skipPassengers) return level.getPushableEntities(pusher, box);
        TickThread.ensureTickThread(level, box, "Cannot getEntities asynchronously");
        Profiler.get().incrementCounter("getEntities");
        Predicate<Entity> pushable = EntitySelector.pushableBy(pusher);
        Predicate<Entity> selector = skipPassengers ? e -> !e.isPassenger() && pushable.test(e) : pushable;
        List<Entity> result = new ArrayList<>();
        // Moonrise's limited overload visits chunks, sections and entities in exactly the same order.
        level.moonrise$getEntityLookup().getEntities(pusher, box, result, selector, limit);
        if (result.size() < limit) {
            PlatformHooks.get().addToGetEntities(level, pusher, box, selector, result);
        }
        return result;
    }

    public static boolean isCrammed(Entity pusher, List<Entity> candidates, int limit, int cramming) {
        int count = 0;
        for (Entity entity : candidates) {
            if (!entity.isPassenger() && ++count >= cramming) return true;
        }
        // Passengers contribute to the original random-roll threshold but not to damage.
        // Only if the prefix was inconclusive do a second, bounded non-passenger query.
        return limit != Integer.MAX_VALUE && candidates.size() >= limit
                && find(pusher, cramming, true).size() >= cramming;
    }
}
