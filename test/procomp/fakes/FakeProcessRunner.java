package procomp.fakes;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.common.Unit;
import procomp.core.process.HostMemory;
import procomp.core.process.ObservedProcess;
import procomp.core.process.ProcessMemory;
import procomp.shell.ports.Clock;
import procomp.shell.ports.ProcessRunner;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class FakeProcessRunner implements ProcessRunner {

    private final Clock clock;
    private long nextPid = 10000;
    private final Map<Long, ObservedProcess> processes = new LinkedHashMap<>();
    private final Map<Long, Long> rssOverrides = new LinkedHashMap<>();
    private final Map<Long, ProcessMemory> memoryOverrides = new LinkedHashMap<>();
    private Optional<HostMemory> hostMemory = Optional.empty();
    private Optional<Long> currentPid = Optional.empty();
    private final List<Long> gcPids = new ArrayList<>();
    private final Map<Long, DomainError> gcErrors = new LinkedHashMap<>();
    private int rssSnapshotCalls = 0;
    private final List<SpawnRequest> spawnedRequests = new ArrayList<>();
    private final List<Long> stoppedPids = new ArrayList<>();
    private DomainError spawnError;
    private java.util.function.Function<SpawnRequest, ExitOutcome> attachedOutcomeHandler =
        _ -> new ExitOutcome.Exited(0);

    public FakeProcessRunner(Clock clock) {
        this.clock = clock;
    }

    public synchronized FakeProcessRunner onAttachedExit(java.util.function.Function<SpawnRequest, ExitOutcome> handler) {
        this.attachedOutcomeHandler = handler;
        return this;
    }

    public synchronized FakeProcessRunner registerProcess(ObservedProcess snapshot) {
        processes.put(snapshot.pid(), snapshot);
        return this;
    }

    public synchronized FakeProcessRunner setRssBytes(long pid, long rssBytes) {
        rssOverrides.put(pid, rssBytes);
        return this;
    }

    public synchronized FakeProcessRunner setProcessMemory(long pid, long rssBytes, long privateBytes) {
        memoryOverrides.put(pid, ProcessMemory.of(rssBytes, privateBytes));
        return this;
    }

    public synchronized FakeProcessRunner setHostMemory(HostMemory hostMemory) {
        this.hostMemory = Optional.of(hostMemory);
        return this;
    }

    public synchronized FakeProcessRunner setCurrentPid(long pid) {
        this.currentPid = Optional.of(pid);
        return this;
    }

    public synchronized FakeProcessRunner failGc(long pid, DomainError error) {
        gcErrors.put(pid, error);
        return this;
    }

    public synchronized List<Long> gcPids() {
        return List.copyOf(gcPids);
    }

    public synchronized int rssSnapshotCalls() {
        return rssSnapshotCalls;
    }

    public synchronized FakeProcessRunner markExited(long pid) {
        processes.remove(pid);
        rssOverrides.remove(pid);
        return this;
    }

    public synchronized FakeProcessRunner failNextSpawn(DomainError error) {
        this.spawnError = error;
        return this;
    }

    public synchronized List<SpawnRequest> spawnedRequests() {
        return List.copyOf(spawnedRequests);
    }

    public synchronized List<Long> stoppedPids() {
        return List.copyOf(stoppedPids);
    }

    @Override
    public synchronized Result<SpawnedProcess, DomainError> spawnDetached(SpawnRequest request) {
        if (spawnError != null) {
            DomainError err = spawnError;
            spawnError = null;
            return Result.err(err);
        }
        spawnedRequests.add(request);
        long pid = nextPid++;
        Instant startedAt = clock.now();
        String cmdLine = String.join(" ", request.command());
        processes.put(pid, new ObservedProcess(
            pid,
            true,
            Optional.of(startedAt),
            Optional.of(cmdLine),
            request.command().subList(1, request.command().size()),
            List.of(),
            Optional.of(64L * 1024 * 1024),
            Optional.of(request.command().get(0))
        ));
        return Result.ok(new SpawnedProcess(pid, startedAt, cmdLine));
    }

    @Override
    public Result<RunningProcess, DomainError> spawnAttached(SpawnRequest request) {
        Result<SpawnedProcess, DomainError> spawnedRes = spawnDetached(request);
        if (spawnedRes.isErr()) {
            return spawnedRes.castError();
        }
        SpawnedProcess spawned = ((Result.Ok<SpawnedProcess, DomainError>) spawnedRes).value();
        java.util.function.Function<SpawnRequest, ExitOutcome> handler;
        synchronized (this) {
            handler = attachedOutcomeHandler;
        }
        return Result.ok(new RunningProcess() {
            @Override
            public long pid() {
                return spawned.pid();
            }

            @Override
            public Instant startedAt() {
                return spawned.startedAt();
            }

            @Override
            public String commandLine() {
                return spawned.commandLine();
            }

            @Override
            public ExitOutcome awaitExit(Optional<Duration> timeout) {
                ExitOutcome outcome = handler.apply(request);
                if (outcome instanceof ExitOutcome.Exited) {
                    synchronized (FakeProcessRunner.this) {
                        processes.remove(spawned.pid());
                    }
                }
                return outcome;
            }
        });
    }

    @Override
    public synchronized Result<Optional<ObservedProcess>, DomainError> inspect(long pid) {
        return Result.ok(Optional.ofNullable(processes.get(pid)));
    }

    @Override
    public synchronized boolean isAlive(long pid) {
        ObservedProcess snap = processes.get(pid);
        return snap != null && snap.alive();
    }

    @Override
    public synchronized Result<Unit, DomainError> stopTree(long pid, Duration gracefulTimeout) {
        stoppedPids.add(pid);
        processes.remove(pid);
        rssOverrides.remove(pid);
        return Result.ok(Unit.VALUE);
    }

    @Override
    public synchronized Map<Long, Long> snapshotRssBytes() {
        rssSnapshotCalls++;
        Map<Long, Long> snapshot = new LinkedHashMap<>();
        for (ObservedProcess proc : processes.values()) {
            if (proc.alive() && proc.rssBytes().isPresent()) {
                snapshot.put(proc.pid(), proc.rssBytes().get());
            }
        }
        snapshot.putAll(rssOverrides);
        return Map.copyOf(snapshot);
    }

    @Override
    public synchronized Map<Long, ProcessMemory> snapshotProcessMemory() {
        Map<Long, Long> rss = snapshotRssBytes();
        Map<Long, ProcessMemory> result = new LinkedHashMap<>();
        for (Map.Entry<Long, Long> entry : rss.entrySet()) {
            result.put(entry.getKey(), ProcessMemory.ofRss(entry.getValue()));
        }
        for (ObservedProcess proc : processes.values()) {
            if (proc.alive() && (proc.rssBytes().isPresent() || proc.privateBytes().isPresent())) {
                result.put(proc.pid(), new ProcessMemory(proc.rssBytes(), proc.privateBytes()));
            }
        }
        result.putAll(memoryOverrides);
        return Map.copyOf(result);
    }

    @Override
    public synchronized Optional<HostMemory> snapshotHostMemory() {
        return hostMemory;
    }

    @Override
    public synchronized Optional<Long> currentPid() {
        return currentPid;
    }

    @Override
    public synchronized Result<String, DomainError> runJvmGc(long pid, Duration timeout) {
        gcPids.add(pid);
        DomainError err = gcErrors.get(pid);
        if (err != null) {
            return Result.err(err);
        }
        return Result.ok("GC.run completed");
    }
}
