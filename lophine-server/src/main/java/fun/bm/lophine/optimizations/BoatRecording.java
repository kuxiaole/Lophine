package fun.bm.lophine.optimizations;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;
import jdk.jfr.RecordingState;

/** On-demand method sampling in this JVM. No attach listener, agent, heap census or packet recording. */
public final class BoatRecording {
    private BoatRecording() {}

    public static Path start() throws IOException {
        return start(Path.of("debug"), Duration.ofSeconds(60));
    }

    static synchronized Path start(Path directory, Duration duration) throws IOException {
        FlightRecorder recorder = FlightRecorder.getFlightRecorder();
        for (Recording other : recorder.getRecordings()) {
            if ("Lophine boats".equals(other.getName()) && other.getState() == RecordingState.RUNNING) {
                throw new IllegalStateException("A boat recording is already running");
            }
        }
        Files.createDirectories(directory);
        Recording recording = new Recording();
        Path file = null;
        try {
            recording.setName("Lophine boats");
            // Minecraft registers some events as enabled by default, including per-address network statistics.
            for (var event : recorder.getEventTypes()) {
                if (event.getName().startsWith("minecraft.")) recording.disable(event.getName());
            }
            recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(10));
            recording.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(20));
            recording.enable("jdk.GarbageCollection");
            recording.enable("jdk.GCPhasePause");
            recording.enable("jdk.ExecuteVMOperation").withThreshold(Duration.ofMillis(10));
            recording.setToDisk(true);
            recording.setMaxSize(64L * 1024L * 1024L);
            recording.setDuration(duration);
            file = Files.createTempFile(directory, "boats-", ".jfr");
            recording.setDestination(file);
            recording.start(); // The JDK writes and closes a recording with a destination when its duration elapses.
            return file;
        } catch (IOException | RuntimeException | Error failure) {
            recording.close();
            if (file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }
    }
}
