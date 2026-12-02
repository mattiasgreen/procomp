package procomp.shell.ports;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.common.Unit;
import procomp.core.process.HostMemory;
import procomp.core.process.ObservedProcess;
import procomp.core.process.ProcessMemory;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * OS process execution and inspection port.
 */
public interface ProcessRunner {

    Result<SpawnedProcess, DomainError> spawnDetached(SpawnRequest request);

    Result<RunningProcess, DomainError> spawnAttached(SpawnRequest request);

    Result<Optional<ObservedProcess>, DomainError> inspect(long pid);

    boolean isAlive(long pid);

    Result<Unit, DomainError> stopTree(long pid, Duration gracefulTimeout);

    /**
     * Best-effort batch snapshot of Resident Set Size (RSS / Working Set) in bytes keyed by OS PID.
     * Never fails; returns an empty map when RSS cannot be read on the host OS.
     */
    default Map<Long, Long> snapshotRssBytes() {
        return Map.of();
    }

    /**
     * Best-effort batch snapshot of process memory (RSS and Private/Committed Bytes) keyed by OS PID.
     * Defaults to adapting {@link #snapshotRssBytes()} when an implementation only provides RSS.
     */
    default Map<Long, ProcessMemory> snapshotProcessMemory() {
        Map<Long, Long> rss = snapshotRssBytes();
        if (rss.isEmpty()) {
            return Map.of();
        }
        Map<Long, ProcessMemory> result = new LinkedHashMap<>(rss.size());
        for (Map.Entry<Long, Long> entry : rss.entrySet()) {
            if (entry.getValue() != null && entry.getValue() >= 0L) {
                result.put(entry.getKey(), ProcessMemory.ofRss(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * Best-effort snapshot of the host machine's physical RAM and virtual commit limits.
     */
    default Optional<HostMemory> snapshotHostMemory() {
        return Optional.empty();
    }

    /**
     * Returns the OS PID of the current {@code procomp} process, or empty in in-memory fakes.
     */
    default Optional<Long> currentPid() {
        return Optional.empty();
    }

    /**
     * Requests a JVM garbage collection on the given OS PID (e.g. via {@code jcmd <pid> GC.run}
     * or in-process {@code System.gc()} when targeting {@link #currentPid()}).
     */
    default Result<String, DomainError> runJvmGc(long pid, Duration timeout) {
        return Result.err(DomainError.of(
            "JVM_GC_UNSUPPORTED",
            "JVM GC execution is not supported by this ProcessRunner",
            Map.of("pid", Long.toString(pid))
        ));
    }

    /**
     * Handle to an attached OS process spawned by {@link #spawnAttached(SpawnRequest)}.
     */
    interface RunningProcess {
        long pid();

        Instant startedAt();

        String commandLine();

        ExitOutcome awaitExit(Optional<Duration> timeout);
    }

    sealed interface ExitOutcome permits ExitOutcome.Exited, ExitOutcome.TimedOut, ExitOutcome.Interrupted {
        record Exited(int exitCode) implements ExitOutcome {}
        record TimedOut() implements ExitOutcome {
            public static final TimedOut INSTANCE = new TimedOut();
        }
        record Interrupted() implements ExitOutcome {
            public static final Interrupted INSTANCE = new Interrupted();
        }
    }

    record SpawnRequest(
        List<String> command,
        Path workingDir,
        Map<String, String> envOverrides,
        Map<String, String> envDisplay,
        Path stdoutLog,
        Path stderrLog
    ) {
        public SpawnRequest(
            List<String> command,
            Path workingDir,
            Map<String, String> envOverrides,
            Path stdoutLog,
            Path stderrLog
        ) {
            this(command, workingDir, envOverrides, maskAllEnv(envOverrides), stdoutLog, stderrLog);
        }

        public SpawnRequest {
            if (command == null || command.isEmpty()) {
                throw new IllegalArgumentException("SpawnRequest command must not be empty");
            }
            command = List.copyOf(command);
            Objects.requireNonNull(workingDir, "workingDir must not be null");
            envOverrides = Collections.unmodifiableMap(new LinkedHashMap<>(envOverrides));
            envDisplay = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(envDisplay, "envDisplay must not be null")));
            Objects.requireNonNull(stdoutLog, "stdoutLog must not be null");
            Objects.requireNonNull(stderrLog, "stderrLog must not be null");
        }

        private static Map<String, String> maskAllEnv(Map<String, String> env) {
            Objects.requireNonNull(env, "envOverrides must not be null");
            Map<String, String> masked = new LinkedHashMap<>();
            for (String key : env.keySet()) {
                masked.put(key, "<masked>");
            }
            return masked;
        }

        @Override
        public String toString() {
            return "SpawnRequest[command=" + command + ", workingDir=" + workingDir
                + ", envKeys=" + envOverrides.keySet() + ", stdoutLog=" + stdoutLog + ", stderrLog=" + stderrLog + "]";
        }
    }

    record SpawnedProcess(long pid, Instant startedAt, String commandLine) {
        public SpawnedProcess {
            if (pid <= 0) {
                throw new IllegalArgumentException("pid must be positive");
            }
            Objects.requireNonNull(startedAt);
            Objects.requireNonNull(commandLine);
        }
    }
}
