package procomp.fakes;

import procomp.core.build.BuildRunRecord;
import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.common.Unit;
import procomp.core.git.GitRunRecord;
import procomp.core.process.LogTailer;
import procomp.core.process.ManagedProcessRecord;
import procomp.shell.ports.LogChunk;
import procomp.shell.ports.LogPage;
import procomp.shell.ports.ProcessKey;
import procomp.shell.ports.StateStore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

public final class InMemoryStateStore implements StateStore {

    private final Path baseStateDir;
    private final Map<String, Map<String, String>> routingByProject = new LinkedHashMap<>();
    private final Map<String, Map<String, ManagedProcessRecord>> serviceProcesses = new LinkedHashMap<>();
    private final Map<String, ManagedProcessRecord> gatewayProcesses = new LinkedHashMap<>();
    private final Map<String, Map<String, BuildRunRecord>> buildRuns = new LinkedHashMap<>();
    private final Map<String, Map<String, GitRunRecord>> gitRuns = new LinkedHashMap<>();
    private final Map<Path, byte[]> logs = new LinkedHashMap<>();

    public InMemoryStateStore() {
        this(Path.of("/in-memory-state").toAbsolutePath().normalize());
    }

    public InMemoryStateStore(Path baseStateDir) {
        this.baseStateDir = baseStateDir.toAbsolutePath().normalize();
    }

    @Override
    public Path projectStateDir(String project) {
        return baseStateDir.resolve(project).normalize();
    }

    @Override
    public synchronized Result<Optional<Map<String, String>>, DomainError> readRouting(String project) {
        Map<String, String> existing = routingByProject.get(project);
        if (existing == null) {
            return Result.ok(Optional.empty());
        }
        return Result.ok(Optional.of(Collections.unmodifiableMap(new LinkedHashMap<>(existing))));
    }

    @Override
    public synchronized Result<Unit, DomainError> writeRouting(String project, Map<String, String> routes) {
        routingByProject.put(project, new LinkedHashMap<>(routes));
        return Result.ok(Unit.VALUE);
    }

    @Override
    public synchronized Result<Optional<ManagedProcessRecord>, DomainError> readManagedProcess(String project, ProcessKey key) {
        return switch (key) {
            case ProcessKey.Service(String svc) -> Result.ok(
                Optional.ofNullable(serviceProcesses.getOrDefault(project, Map.of()).get(svc))
            );
            case ProcessKey.Gateway _ -> Result.ok(Optional.ofNullable(gatewayProcesses.get(project)));
            case ProcessKey.Build _ -> throw new IllegalArgumentException(
                "ProcessKey.Build must use readBuildRun/writeBuildRun/deleteBuildRun"
            );
            case ProcessKey.Git _ -> throw new IllegalArgumentException(
                "ProcessKey.Git must use readGitRun/writeGitRun"
            );
        };
    }

    @Override
    public synchronized Result<Unit, DomainError> writeManagedProcess(String project, ProcessKey key, ManagedProcessRecord record) {
        switch (key) {
            case ProcessKey.Service(String svc) ->
                serviceProcesses.computeIfAbsent(project, _ -> new LinkedHashMap<>()).put(svc, record);
            case ProcessKey.Gateway _ -> gatewayProcesses.put(project, record);
            case ProcessKey.Build _ -> throw new IllegalArgumentException(
                "ProcessKey.Build must use readBuildRun/writeBuildRun/deleteBuildRun"
            );
            case ProcessKey.Git _ -> throw new IllegalArgumentException(
                "ProcessKey.Git must use readGitRun/writeGitRun"
            );
        }
        return Result.ok(Unit.VALUE);
    }

    @Override
    public synchronized Result<Unit, DomainError> deleteManagedProcess(String project, ProcessKey key) {
        switch (key) {
            case ProcessKey.Service(String svc) -> {
                Map<String, ManagedProcessRecord> map = serviceProcesses.get(project);
                if (map != null) {
                    map.remove(svc);
                }
            }
            case ProcessKey.Gateway _ -> gatewayProcesses.remove(project);
            case ProcessKey.Build _ -> throw new IllegalArgumentException(
                "ProcessKey.Build must use readBuildRun/writeBuildRun/deleteBuildRun"
            );
            case ProcessKey.Git _ -> throw new IllegalArgumentException(
                "ProcessKey.Git must use readGitRun/writeGitRun"
            );
        }
        return Result.ok(Unit.VALUE);
    }

    @Override
    public synchronized Result<Optional<BuildRunRecord>, DomainError> readBuildRun(String project, String serviceName) {
        return Result.ok(Optional.ofNullable(buildRuns.getOrDefault(project, Map.of()).get(serviceName)));
    }

    @Override
    public synchronized Result<Unit, DomainError> writeBuildRun(String project, String serviceName, BuildRunRecord record) {
        buildRuns.computeIfAbsent(project, _ -> new LinkedHashMap<>()).put(serviceName, record);
        return Result.ok(Unit.VALUE);
    }

    @Override
    public synchronized Result<Optional<GitRunRecord>, DomainError> readGitRun(String project, String repositoryName) {
        return Result.ok(Optional.ofNullable(gitRuns.getOrDefault(project, Map.of()).get(repositoryName)));
    }

    @Override
    public synchronized Result<Unit, DomainError> writeGitRun(String project, String repositoryName, GitRunRecord record) {
        gitRuns.computeIfAbsent(project, _ -> new LinkedHashMap<>()).put(repositoryName, record);
        return Result.ok(Unit.VALUE);
    }

    @Override
    public Path logPath(String project, ProcessKey key, boolean stderr) {
        String baseName = switch (key) {
            case ProcessKey.Service(String svc) -> svc;
            case ProcessKey.Gateway _ -> "gateway";
            case ProcessKey.Build(String svc) -> svc + ".build";
            case ProcessKey.Git(String repo) -> repo + ".git";
        };
        String suffix = stderr ? ".err.log" : ".out.log";
        return projectStateDir(project).resolve("logs").resolve(baseName + suffix);
    }

    public synchronized InMemoryStateStore appendLog(Path logPath, String text) {
        Path norm = logPath.toAbsolutePath().normalize();
        byte[] prev = logs.getOrDefault(norm, new byte[0]);
        byte[] added = text.getBytes(StandardCharsets.UTF_8);
        byte[] combined = new byte[prev.length + added.length];
        System.arraycopy(prev, 0, combined, 0, prev.length);
        System.arraycopy(added, 0, combined, prev.length, added.length);
        logs.put(norm, combined);
        return this;
    }

    public synchronized InMemoryStateStore replaceLog(Path logPath, String text) {
        Path norm = logPath.toAbsolutePath().normalize();
        logs.put(norm, text.getBytes(StandardCharsets.UTF_8));
        return this;
    }

    @Override
    public synchronized Result<String, DomainError> readLogText(Path logPath) {
        byte[] data = logs.get(logPath.toAbsolutePath().normalize());
        if (data == null) {
            return Result.err(DomainError.of("LOG_NOT_FOUND", "Log file not found: " + logPath, Map.of("path", logPath.toString())));
        }
        return Result.ok(new String(data, StandardCharsets.UTF_8));
    }

    @Override
    public synchronized Result<LogChunk, DomainError> readLogChunk(Path logPath, long byteOffset) {
        byte[] data = logs.get(logPath.toAbsolutePath().normalize());
        if (data == null) {
            return Result.err(DomainError.of("LOG_NOT_FOUND", "Log file not found: " + logPath, Map.of("path", logPath.toString())));
        }
        int start = byteOffset > data.length ? 0 : (int) Math.max(0, byteOffset);
        String text = new String(data, start, data.length - start, StandardCharsets.UTF_8);
        return Result.ok(new LogChunk(text, data.length));
    }

    @Override
    public synchronized Result<LogPage, DomainError> readLogPageBackward(
        Path logPath,
        OptionalLong beforeOffset,
        int maxLines,
        int maxBytes
    ) {
        if (maxLines < 0) {
            throw new IllegalArgumentException("maxLines must be non-negative: " + maxLines);
        }
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive: " + maxBytes);
        }
        if (beforeOffset.isPresent() && beforeOffset.getAsLong() < 0) {
            throw new IllegalArgumentException("beforeOffset must be non-negative: " + beforeOffset.getAsLong());
        }
        byte[] data = logs.get(logPath.toAbsolutePath().normalize());
        if (data == null) {
            return Result.err(DomainError.of("LOG_NOT_FOUND", "Log file not found: " + logPath, Map.of("path", logPath.toString())));
        }
        long size = data.length;
        long endOffset;
        if (beforeOffset.isPresent()) {
            long requested = beforeOffset.getAsLong();
            if (requested > size) {
                return Result.ok(new LogPage("", 0L, 0L, false, true));
            }
            endOffset = requested;
        } else {
            endOffset = size;
        }
        if (endOffset == 0L || maxLines == 0) {
            return Result.ok(new LogPage("", endOffset, endOffset, endOffset > 0L, false));
        }
        long windowStart = Math.max(0L, endOffset - maxBytes);
        byte[] sliceBytes = Arrays.copyOfRange(data, (int) windowStart, (int) endOffset);
        LogTailer.BackwardSlice slice = LogTailer.sliceBackward(sliceBytes, windowStart, maxLines);
        return Result.ok(new LogPage(slice.text(), slice.startOffset(), slice.endOffset(), slice.hasOlder(), false));
    }
}
