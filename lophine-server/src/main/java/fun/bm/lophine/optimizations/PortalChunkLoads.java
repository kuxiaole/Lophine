package fun.bm.lophine.optimizations;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.leafprofiler.LProfilerRegistry;
import ca.spottedleaf.moonrise.common.util.TickThread;
import fun.bm.lophine.config.modules.optimizations.DenseBoatsConfig;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;

/**
 * Owned by the destination PortalForcer. Only joins identical, already pending
 * chunk requests. No wait window, extra ticket, saved exit or shared POI result.
 */
public final class PortalChunkLoads {
    private static final int JOINED = LProfilerRegistry.GLOBAL_REGISTRY.getOrCreateCounter("Portal V2.6 joined preloads");
    private static final int SHARED = LProfilerRegistry.GLOBAL_REGISTRY.getOrCreateCounter("Portal V2.6 shared preloads");
    private static final int RETRIED = LProfilerRegistry.GLOBAL_REGISTRY.getOrCreateCounter("Portal V2.6 preload retries");
    private static final int MAX_PENDING = 256, MAX_GROUP = 16;
    private final ServerLevel destination;
    private final HashMap<Window, Batch> pending = new HashMap<>();

    private record Window(int x0, int x1, int z0, int z1, long tick) {
        Window(BlockPos pos, int radius, long tick) {
            this((pos.getX() - radius) >> 4, (pos.getX() + radius) >> 4,
                 (pos.getZ() - radius) >> 4, (pos.getZ() + radius) >> 4, tick);
        }
    }

    private static final class Batch {
        final ArrayList<Consumer<List<ChunkAccess>>> followers = new ArrayList<>();
        boolean completed;
    }

    public PortalChunkLoads(ServerLevel destination) {
        this.destination = destination;
    }

    public void load(BlockPos pos, int radius, long tick, boolean mob, Consumer<List<ChunkAccess>> callback) {
        if (!mob) {
            // Keep the 26.4.1 coordinator for players, vehicles and other non-mob requests.
            // Mob groups and retries go directly to Moonrise to avoid joining again across ticks.
            destination.portalSearchChunkLoadCoordinator.loadChunksAsync(pos, radius, Priority.HIGH, callback);
            return;
        }
        if (!DenseBoatsConfig.enabled || !DenseBoatsConfig.sharePortalChunkLoads || radius < 0 || radius > 160) {
            submit(pos, radius, callback);
            return;
        }
        Window key = new Window(pos, radius, tick);
        Batch batch;
        boolean joined;
        // Source regions may submit concurrently. Never schedule loads or call
        // into Minecraft while holding the map lock (synchronous completion is legal).
        synchronized (pending) {
            Batch active = pending.get(key);
            joined = active != null;
            if (joined) {
                active.followers.add(callback);
                // Seal a full group. The next arrival can start another load right away.
                if (active.followers.size() == MAX_GROUP - 1) pending.remove(key);
                batch = null;
            } else if (pending.size() < MAX_PENDING) {
                batch = new Batch();
                pending.put(key, batch);
            } else {
                batch = null;
            }
        }
        if (joined) {
            // Source-side join is distinct from actual reuse on the destination thread.
            BoatProfile.event(JOINED, 1);
            return;
        }
        if (batch == null) {
            submit(pos, radius, callback);
            return;
        }
        try {
            submit(pos, radius, chunks -> {
                if (!detach(key, batch)) return;
                boolean share = !batch.followers.isEmpty()
                    && chunks.size() == (key.x1 - key.x0 + 1) * (key.z1 - key.z0 + 1)
                    && TickThread.isTickThreadFor(destination, key.x0, key.z0, key.x1, key.z1);
                // The original load still holds all tickets until this callback exits.
                // Incomplete loads and regions spanning multiple owners must retry separately.
                try {
                    callback.accept(chunks);
                } finally {
                    deliver(pos, radius, batch, share ? chunks : null);
                }
            });
        } catch (RuntimeException | Error failure) {
            // A scheduler can reject the first request after other threads have joined.
            if (detach(key, batch)) deliver(pos, radius, batch, null);
            throw failure;
        }
    }

    private boolean detach(Window key, Batch batch) {
        synchronized (pending) {
            if (batch.completed) return false;
            batch.completed = true;
            pending.remove(key, batch); // a sealed batch may already have a successor
            return true;
        }
    }

    private void deliver(BlockPos pos, int radius, Batch batch, @Nullable List<ChunkAccess> chunks) {
        if (batch.followers.isEmpty()) return;
        BoatProfile.event(chunks == null ? RETRIED : SHARED, batch.followers.size());
        for (var callback : batch.followers) {
            try {
                if (chunks == null) submit(pos, radius, callback);
                else callback.accept(chunks);
            } catch (RuntimeException | Error failure) {
                // Like individual Moonrise callbacks, one failure cannot drop the remaining mobs.
                fun.bm.lophine.LophineLogger.LOGGER.error("Failed to complete a portal chunk request", failure);
            }
        }
    }

    private void submit(BlockPos pos, int radius, Consumer<List<ChunkAccess>> callback) {
        destination.moonrise$loadChunksAsync(pos, radius, ChunkStatus.EMPTY, Priority.HIGH, callback);
    }
}
