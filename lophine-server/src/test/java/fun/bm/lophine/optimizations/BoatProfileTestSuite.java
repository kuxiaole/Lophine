package fun.bm.lophine.optimizations;

import ca.spottedleaf.leafprofiler.LProfilerRegistry;
import ca.spottedleaf.leafprofiler.RegionizedProfiler;
import ca.spottedleaf.profiler.ProfileGraph;
import ca.spottedleaf.profiler.Profiler;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.nio.file.Path;
import java.time.Duration;
import jdk.jfr.FlightRecorder;
import jdk.jfr.RecordingState;
import jdk.jfr.consumer.RecordingFile;
import net.minecraft.util.profiling.jfr.JvmProfiler;
import net.minecraft.util.profiling.jfr.event.NetworkSummaryEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mockStatic;

class BoatProfileTestSuite {
    @Test
    void timedRecordingExcludesMinecraftNetworkEventsAndRejectsDuplicates(@TempDir Path directory) throws Exception {
        assertTrue(JvmProfiler.INSTANCE.isAvailable());
        var file = BoatRecording.start(directory, Duration.ofSeconds(2));
        try (var recording = FlightRecorder.getFlightRecorder().getRecordings().stream()
                .filter(r -> "Lophine boats".equals(r.getName())).findFirst().orElseThrow()) {
            assertThrows(IllegalStateException.class, () -> BoatRecording.start(directory, Duration.ofSeconds(2)));
            assertFalse(NetworkSummaryEvent.TYPE.isEnabled());
            new NetworkSummaryEvent("test-only").commit();
            long start = System.nanoTime();
            while (recording.getState() != RecordingState.CLOSED && System.nanoTime() - start < 10_000_000_000L) {
                Thread.sleep(50L);
            }
            assertEquals(RecordingState.CLOSED, recording.getState());
        }
        try (var data = new RecordingFile(file)) {
            while (data.hasMoreEvents()) {
                String name = data.readEvent().getEventType().getName();
                assertFalse(name.startsWith("minecraft.") || name.contains("ObjectCount"), name);
            }
        }
        assertFalse(JvmProfiler.INSTANCE.isRunning());
    }

    @Test
    void noSamplingOutsideProfiler() {
        for (int i = 0; i < 32; ++i) assertNull(BoatProfile.begin(7, i));
    }

    @Test
    void realRegionDumpContainsRotatingSamplesAndClosesOnFailure() throws Exception {
        var data = new Profiler(LProfilerRegistry.GLOBAL_REGISTRY, new ProfileGraph());
        var constructor = RegionizedProfiler.Handle.class.getDeclaredConstructor(
            Profiler.class, boolean.class, RegionizedProfiler.class, ThreadedRegionizer.ThreadedRegion.class);
        constructor.setAccessible(true);
        var handle = constructor.newInstance(data, false, null, null);
        try (var scheduler = mockStatic(TickRegionScheduler.class)) {
            scheduler.when(TickRegionScheduler::getProfiler).thenReturn(handle);
            handle.startTick();
            int sampled = 0;
            for (int tick = 0; tick < 32; ++tick) {
                try (var p = BoatProfile.begin(7, tick)) {
                    if (p == null) continue;
                    ++sampled;
                    p.count(BoatProfile.HIT);
                    p.phase(BoatProfile.BASE);
                    p.phase(BoatProfile.MOTION);
                    p.count(BoatProfile.SUPPORTED);
                    p.phase(BoatProfile.EVENTS);
                    p.phase(BoatProfile.EFFECTS);
                    p.phase(BoatProfile.PICKUP);
                }
            }
            assertEquals(2, sampled);
            assertThrows(IllegalStateException.class, () -> {
                try (var p = BoatProfile.begin(7, 9)) {
                    assertNotNull(p);
                    p.phase(BoatProfile.BASE);
                    throw new IllegalStateException("simulated failed tick");
                }
            });
            handle.stopTick();
        }
        String dump = String.join("\n", data.copyAccumulated().dumpToString());
        for (String name : new String[]{"Boat V2.6 samples", "Boat sample 1 in 16", "Boat status", "Boat cache hit", "Boat base tick",
                "Boat motion", "Boat gravity shortcut", "Boat vehicle events", "Boat block effects and paddles", "Boat pickup and pushing"}) {
            assertTrue(dump.contains(name), dump);
        }
    }
}
