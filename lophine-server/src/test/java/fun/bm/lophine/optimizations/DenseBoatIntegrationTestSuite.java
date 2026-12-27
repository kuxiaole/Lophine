package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.chunk.ChunkData;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import fun.bm.lophine.config.modules.optimizations.DenseBoatsConfig;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import org.bukkit.event.EventPriority;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DenseBoatIntegrationTestSuite {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void countsOnlySuccessfulSliceChanges() {
        ServerLevel level = mock(ServerLevel.class);
        ChunkEntitySlices west = slices(level, 0);
        ChunkEntitySlices east = slices(level, 1);
        AbstractBoat boat = mock(AbstractBoat.class);
        doReturn(EntityTypes.OAK_BOAT).when(boat).getType();

        assertTrue(west.addEntity(boat, 3));
        assertFalse(west.addEntity(boat, 3));
        assertEquals(1, west.lophine$boatDensity.count());
        assertTrue(west.removeEntity(boat, 3));
        assertFalse(west.removeEntity(boat, 3));
        assertTrue(east.addEntity(boat, 3));
        assertEquals(0, west.lophine$boatDensity.count());
        assertEquals(1, east.lophine$boatDensity.count());
    }

    @Test
    void readsChangedGroundWithoutCachingFriction() {
        ServerLevel level = mock(ServerLevel.class);
        EntityLookup lookup = mock(EntityLookup.class);
        when(level.moonrise$getEntityLookup()).thenReturn(lookup);
        ChunkEntitySlices center = slices(level, 0);
        when(lookup.getChunk(0, 0)).thenReturn(center);
        for (int i = 0; i < DenseBoatsConfig.activateAt; ++i) center.lophine$boatDensity.addBoat();

        AbstractBoat boat = mock(AbstractBoat.class);
        when(boat.level()).thenReturn(level);
        when(boat.blockPosition()).thenReturn(new BlockPos(4, 64, 4));
        when(boat.getBoundingBox()).thenReturn(new AABB(3.3125, 64, 3.3125, 4.6875, 64.5625, 4.6875));
        when(boat.getGroundFriction()).thenCallRealMethod();
        try (var threads = mockStatic(TickThread.class)) {
            threads.when(() -> TickThread.isTickThreadFor(level, 0, 0)).thenReturn(true);
            for (Block ground : new Block[]{Blocks.STONE, Blocks.BLUE_ICE, Blocks.OAK_STAIRS, Blocks.LILY_PAD, Blocks.AIR}) {
                doAnswer(call -> {
                    BlockPos pos = call.getArgument(0);
                    return (pos.getY() == 63 ? ground : Blocks.AIR).defaultBlockState();
                }).when(level).getBlockState(any(BlockPos.class));
                float original;
                DenseBoatsConfig.groundFriction = false;
                try {
                    original = boat.getGroundFriction();
                } finally {
                    DenseBoatsConfig.groundFriction = true;
                }
                assertEquals(original, boat.getGroundFriction(), ground.toString());
                assertTrue(center.lophine$boatDensity.isDense());
            }
        }
    }

    @Test
    void respectsRegionOwnershipAndSpawnEventListeners() {
        ServerLevel level = mock(ServerLevel.class);
        EntityLookup lookup = mock(EntityLookup.class);
        when(level.moonrise$getEntityLookup()).thenReturn(lookup);
        ChunkEntitySlices west = slices(level, 0);
        ChunkEntitySlices east = slices(level, 1);
        when(lookup.getChunk(0, 0)).thenReturn(west);
        when(lookup.getChunk(1, 0)).thenReturn(east);
        for (int i = 0; i < DenseBoatsConfig.activateAt; ++i) east.lophine$boatDensity.addBoat();

        BlockPos pos = new BlockPos(15, 60, 2);
        try (var threads = mockStatic(TickThread.class)) {
            threads.when(() -> TickThread.isTickThreadFor(level, 0, 0)).thenReturn(true);
            assertFalse(DenseBoatOptimizations.optimizeFriction(level, pos));
            verify(lookup, never()).getChunk(1, 0);

            threads.when(() -> TickThread.isTickThreadFor(level, 1, 0)).thenReturn(true);
            when(level.getGameTime()).thenReturn(20L);
            assertTrue(DenseBoatOptimizations.optimizeFriction(level, pos));
            assertTrue(DenseBoatOptimizations.canReuseSpawnCandidate(level, pos));
            verify(lookup, times(1)).getChunk(1, 0);

            RegisteredListener listener = mock(RegisteredListener.class);
            when(listener.getPriority()).thenReturn(EventPriority.NORMAL);
            var handlers = PreCreatureSpawnEvent.getHandlerList();
            handlers.register(listener);
            try {
                assertFalse(DenseBoatOptimizations.canReuseSpawnCandidate(level, pos));
                assertTrue(DenseBoatOptimizations.optimizeFriction(level, pos));
            } finally {
                handlers.unregister(listener);
            }

            east.status = FullChunkStatus.INACCESSIBLE;
            when(level.getGameTime()).thenReturn(40L);
            assertFalse(DenseBoatOptimizations.optimizeFriction(level, pos));
            assertFalse(DenseBoatOptimizations.canReuseSpawnCandidate(level, pos));
        }
    }

    private static ChunkEntitySlices slices(ServerLevel level, int x) {
        return new ChunkEntitySlices(level, x, 0, FullChunkStatus.ENTITY_TICKING, new ChunkData(), -4, 19);
    }
}
