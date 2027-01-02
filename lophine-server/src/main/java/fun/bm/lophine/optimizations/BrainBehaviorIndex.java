package fun.bm.lophine.optimizations;

import java.util.Map;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.schedule.Activity;

/** One immutable registration order per brain. Activity membership and statuses remain live. */
public final class BrainBehaviorIndex<E extends LivingEntity> {
    private final Activity[] groups;
    private final int[] ends;
    private final BehaviorControl<? super E>[] ordered;
    private final BehaviorControl<? super E>[] running;
    private boolean ticking;

    @SuppressWarnings("unchecked")
    public BrainBehaviorIndex(Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> byPriority) {
        int count = 0;
        int total = 0;
        for (var byActivity : byPriority.values()) {
            count += byActivity.size();
            for (var group : byActivity.values()) total += group.size();
        }
        groups = new Activity[count];
        ends = new int[count];
        ordered = new BehaviorControl[total];
        running = new BehaviorControl[total];
        int index = 0, group = 0;
        for (var byActivity : byPriority.values()) {
            for (var entry : byActivity.entrySet()) {
                groups[group] = entry.getKey();
                for (var behavior : entry.getValue()) ordered[index++] = behavior;
                ends[group++] = index;
            }
        }
    }

    public void start(Set<Activity> active, ServerLevel level, E body, long time) {
        for (int group = 0, start = 0; group < groups.length; group++) {
            int end = ends[group];
            // A behavior can change the active set in this tick. Check once per original group.
            if (active.contains(groups[group])) {
                for (int i = start; i < end; i++) {
                    var behavior = ordered[i];
                    if (behavior.getStatus() == Behavior.Status.STOPPED) behavior.tryStart(level, body, time);
                }
            }
            start = end;
        }
    }

    public void tickRunning(ServerLevel level, E body, long time) {
        // Capture a snapshot before invoking anything. Reentrant ticks cannot overwrite the outer snapshot.
        boolean nested = ticking;
        var snapshot = nested ? running.clone() : running;
        ticking = true;
        try {
            int size = 0;
            for (var behavior : ordered) {
                if (behavior.getStatus() == Behavior.Status.RUNNING) snapshot[size++] = behavior;
            }
            for (int i = 0; i < size; i++) snapshot[i].tickOrStop(level, body, time);
        } finally {
            ticking = nested;
        }
    }
}
