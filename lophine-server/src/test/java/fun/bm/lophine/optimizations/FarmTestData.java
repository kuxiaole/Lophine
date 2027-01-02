package fun.bm.lophine.optimizations;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.poi_lookup.PoiAccess;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;

import static org.mockito.Mockito.*;

/** In-memory section storage. Both versions run the actual PoiAccess lookup and sorting code. */
final class FarmTestData extends PoiManager {
    final Long2ObjectOpenHashMap<Optional<PoiSection>> sections = new Long2ObjectOpenHashMap<>();
    final LongArrayList visited = new LongArrayList();
    final Holder<PoiType> type = Holder.direct(new PoiType(Set.of(), 1, 1));
    boolean trace;

    private FarmTestData(ServerLevel level) {
        super(null, null, null, false, null, level);
        sections.defaultReturnValue(Optional.empty());
    }

    static FarmTestData create() {
        ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        when(level.getMinSectionY()).thenReturn(-4);
        when(level.getMaxSectionY()).thenReturn(19);
        try (var unused = mockConstruction(SimpleRegionStorage.class)) {
            return new FarmTestData(level);
        }
    }

    void populate(BlockPos pos) {
        var section = sections.computeIfAbsent(CoordinateUtils.getChunkSectionKey(pos),
            key -> Optional.of(new PoiSection(() -> {})));
        section.orElseThrow().add(pos, type);
    }

    @Override
    public Optional<PoiSection> get(long pos) {
        if (trace) visited.add(pos);
        return sections.get(pos);
    }

    @Override
    public Optional<PoiSection> getOrLoad(long pos) {
        return get(pos);
    }

    List<PoiRecord> search(BlockPos origin, int range, double maxDistanceSq, int count, boolean load) {
        var found = new ArrayList<PoiRecord>();
        PoiAccess.findNearestPoiRecords(this, t -> true, p -> (p.getX() & 7) != 3,
            origin, range, maxDistanceSq, Occupancy.HAS_SPACE, load, count, found);
        return found;
    }
}
