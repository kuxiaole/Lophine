package fun.bm.lophine.optimizations;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DenseBoatTestSuite {
    @Test
    void countsEachNeighbourOnceAcrossNegativeChunkBoundaries() {
        BoatDensity center = new BoatDensity();
        center.addBoat();
        Set<String> visited = new HashSet<>();
        int total = center.sample(0, -1, 0, (x, z) -> {
            assertTrue(x >= -2 && x <= 0 && z >= -1 && z <= 1);
            assertFalse(x == -1 && z == 0);
            assertTrue(visited.add(x + "," + z));
            return x == 0 && z == 1 ? 31 : 0;
        }, 32, 16);
        assertEquals(8, visited.size());
        assertEquals(32, total);
        assertTrue(center.isDense());
    }

    @Test
    void entersAndExitsAtSeparateThresholds() {
        BoatDensity density = new BoatDensity();
        for (int i = 0; i < 31; ++i) density.addBoat();
        density.sample(0, 0, 0, (x, z) -> 0, 32, 16);
        assertFalse(density.isDense());
        density.addBoat();
        density.sample(20, 0, 0, (x, z) -> 0, 32, 16);
        assertTrue(density.isDense());
        for (int i = 0; i < 15; ++i) density.removeBoat();
        density.sample(40, 0, 0, (x, z) -> 0, 32, 16);
        assertTrue(density.isDense());
        density.removeBoat();
        density.sample(60, 0, 0, (x, z) -> 0, 32, 16);
        assertFalse(density.isDense());
    }

    @Test
    void movementDoesNotDoubleCountAndNewSlicesStartEmpty() {
        BoatDensity first = new BoatDensity();
        BoatDensity second = new BoatDensity();
        first.addBoat();
        second.addBoat();
        first.removeBoat();
        second.addBoat();
        assertEquals(0, first.count());
        assertEquals(2, first.sample(1, 0, 0, (x, z) -> x == 1 && z == 0 ? second.count() : 0, 2, 0));
        assertTrue(first.isDense());
        BoatDensity reloaded = new BoatDensity();
        assertFalse(reloaded.isDense());
        assertEquals(0, first.sample(21, 0, 0, (x, z) -> reloaded.count(), 2, 0));
        assertFalse(first.isDense());
    }

    @Test
    void resamplesOnClockRollbackAndClampsInvalidSettings() {
        BoatDensity density = new BoatDensity();
        assertTrue(density.needsCheck(100, 20));
        density.sample(100, 0, 0, (x, z) -> 0, 0, -1);
        assertFalse(density.isDense());
        assertFalse(density.needsCheck(119, 20));
        assertTrue(density.needsCheck(120, 20));
        assertTrue(density.needsCheck(99, 20));
        assertFalse(density.needsCheck(100, 0));
        assertTrue(density.needsCheck(101, 0));
        density.addBoat();
        density.sample(101, 0, 0, (x, z) -> 0, 1, 99);
        density.sample(102, 0, 0, (x, z) -> 0, 1, 99);
        assertTrue(density.isDense());
        density.removeBoat();
        density.sample(103, 0, 0, (x, z) -> 0, 1, -1);
        assertFalse(density.isDense());
    }

    @Test
    void matchesOriginalGroundIntersectionsIncludingEdgesAndOffsets() {
        VoxelShape slab = Shapes.box(0, 0, 0, 1, 0.5, 1);
        VoxelShape stairs = Shapes.or(slab, Shapes.box(0, 0.5, 0, 0.5, 1, 1));
        VoxelShape[] shapes = { Shapes.empty(), Shapes.block(), slab, stairs, slab.move(0.2, 0.1, -0.1) };
        for (int x : new int[]{-29999980, -17, 0, 16, 29999980}) {
            BlockPos pos = new BlockPos(x, 63, -x);
            for (double dx : new double[]{-1.375, -0.75, 0, 0.5, 0.99999995, 0.9999998, 1}) {
                for (double dy : new double[]{0, 0.5, 0.6, 1, 1.00099995, 1.001, 2}) {
                    AABB box = new AABB(x + dx, 63 + dy - 0.001, -x, x + dx + 1.375, 63 + dy, -x + 1.375);
                    VoxelShape boat = Shapes.create(box);
                    for (VoxelShape shape : shapes) {
                        boolean original = Shapes.joinIsNotEmpty(shape.move(pos), boat, BooleanOp.AND);
                        assertEquals(original, DenseBoatOptimizations.intersectsGround(shape, pos, box),
                                () -> "Mismatch for " + shape + " at " + pos + " against " + box);
                    }
                }
            }
        }
    }
}
