package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.chunk.ChunkData;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import fun.bm.lophine.config.modules.optimizations.BoundedPushSearchConfig;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import net.minecraft.network.Connection;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RegionSafetyTestSuite {
    @BeforeAll
    static void bootstrap() {
        org.bukkit.support.RegistryHelper.setup(net.minecraft.world.flag.FeatureFlags.VANILLA_SET);
        io.papermc.paper.configuration.GlobalConfigTestingBase.setupGlobalConfigForTest(org.bukkit.support.RegistryHelper.registryAccess());
    }

    @Test
    void nativePlayerRemovalDescriptorAndOwnership() throws Throwable {
        RegionizedWorldData region = mock(RegionizedWorldData.class);
        ServerPlayer player = mock(ServerPlayer.class);
        ServerGamePacketListenerImpl listener = mock(ServerGamePacketListenerImpl.class);
        Connection simulated = mock(Connection.class);
        Connection other = mock(Connection.class);
        var connections = new ca.spottedleaf.moonrise.common.list.ReferenceList<>(new Connection[0]);
        connections.add(other);
        connections.add(simulated);
        var field = RegionizedWorldData.class.getField("connections");
        field.setAccessible(true);
        field.set(region, connections);
        var link = listener.getClass().getField("connection");
        link.setAccessible(true);
        link.set(listener, simulated);
        player.connection = listener;
        doCallRealMethod().when(region).removeConnection(any(ServerPlayer.class));
        var remove = MethodHandles.publicLookup().findVirtual(RegionizedWorldData.class, "removeConnection",
                MethodType.methodType(void.class, ServerPlayer.class));
        try (var scheduler = mockStatic(TickRegionScheduler.class)) {
            assertThrows(IllegalStateException.class, () -> region.removeConnection(player));
            assertEquals(2, connections.size());
            scheduler.when(TickRegionScheduler::getCurrentRegionizedWorldData).thenReturn(region);
            remove.invokeExact(region, player);
            remove.invokeExact(region, player);
            player.connection = null;
            remove.invokeExact(region, player);
            assertEquals(1, connections.size());
            assertSame(other, connections.getChecked(0));
            verify(listener, times(2)).resumeFlushing();
            verifyNoInteractions(other, simulated);
        }
    }

    @Test
    void limitPreservesConfiguredRulesAndCanBeDisabled() {
        boolean enabled = BoundedPushSearchConfig.enabled;
        try {
            BoundedPushSearchConfig.enabled = true;
            assertEquals(24, BoundedPushSearch.limit(8, 24, false));
            assertEquals(8, BoundedPushSearch.limit(8, 0, false));
            assertEquals(24, BoundedPushSearch.limit(0, 24, false));
            assertEquals(37, BoundedPushSearch.limit(37, 24, false));
            assertEquals(1, BoundedPushSearch.limit(0, 0, false));
            assertEquals(Integer.MAX_VALUE, BoundedPushSearch.limit(8, 24, true));
            BoundedPushSearchConfig.enabled = false;
            assertEquals(Integer.MAX_VALUE, BoundedPushSearch.limit(8, 24, false));
        } finally {
            BoundedPushSearchConfig.enabled = enabled;
        }
    }

    @Test
    void boundedMoonriseQueryKeepsPushOrderAndPassengerCrammingRules() {
        var level = mock(ServerLevel.class);
        var lookup = mock(EntityLookup.class);
        when(level.moonrise$getEntityLookup()).thenReturn(lookup);
        var slices = new ChunkEntitySlices(level, 0, 0, FullChunkStatus.ENTITY_TICKING, new ChunkData(), -4, 19);
        var box = new AABB(2, 64, 2, 3, 65, 3);
        Entity pusher = mock(Entity.class);
        when(pusher.level()).thenReturn(level);
        when(pusher.getBoundingBox()).thenReturn(box);
        when(pusher.canCollideWithBukkit(any())).thenReturn(true);
        var all = new ArrayList<Entity>();
        for (int i = 0; i < 48; ++i) {
            Entity e = mock(Entity.class);
            when(e.getId()).thenReturn(i + 1);
            doReturn(EntityTypes.ZOMBIE).when(e).getType();
            when(e.getBoundingBox()).thenReturn(box);
            when(e.isPushable()).thenReturn(i != 5);
            when(e.canCollideWithBukkit(pusher)).thenReturn(true);
            when(e.isPassenger()).thenReturn(i < 2);
            if (i != 5) all.add(e);
            assertTrue(slices.addEntity(e, 4));
        }
        doAnswer(inv -> {
            List<Entity> into = inv.getArgument(2);
            Predicate<Entity> predicate = inv.getArgument(3);
            int maxCount = inv.getArgument(4);
            slices.getEntities(pusher, box, into, predicate, maxCount);
            return null;
        }).when(lookup).getEntities(same(pusher), same(box), anyList(), any(), anyInt());
        try (var threads = mockStatic(TickThread.class)) {
            var prefix = BoundedPushSearch.find(pusher, 24, false);
            assertEquals(all.subList(0, 24), prefix);
            verify(all.getLast(), never()).isPushable();
            assertTrue(BoundedPushSearch.isCrammed(pusher, prefix, 24, 24));
            assertFalse(BoundedPushSearch.isCrammed(pusher, prefix.subList(0, 23), 24, 24));
            for (int i = 24; i < all.size(); ++i) when(all.get(i).isPassenger()).thenReturn(true);
            assertFalse(BoundedPushSearch.isCrammed(pusher, prefix, 24, 24));
            assertTrue(BoundedPushSearch.isCrammed(pusher, prefix, 24, 22));
            assertEquals(all.subList(0, 8), BoundedPushSearch.find(pusher, 8, false));
        }
    }
}
