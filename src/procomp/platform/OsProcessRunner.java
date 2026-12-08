package procomp.platform;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.common.Unit;
import procomp.core.process.HostMemory;
import procomp.core.process.LogRotation;
import procomp.core.process.ObservedProcess;
import procomp.core.process.ParentProcess;
import procomp.core.process.ProcessMemory;
import procomp.shell.ports.ProcessRunner;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Cross-platform OS {@link ProcessRunner} adapter backed by {@link ProcessBuilder} and {@link ProcessHandle},
 * with best-effort batch RSS snapshots via {@code tasklist /FO CSV /NH} (Windows) or {@code ps -eo pid=,rss=} (POSIX).
 */
public final class OsProcessRunner implements ProcessRunner {

    private static final int MAX_PARENT_DEPTH = 64;
    private static final Duration FORCE_KILL_WAIT = Duration.ofSeconds(5);
    private static final long RSS_COMMAND_TIMEOUT_SECONDS = 5L;

    private final long maxLogFileBytes;
    private final int maxLogBackups;

    public OsProcessRunner() {
        this(LogRotation.DEFAULT_MAX_FILE_BYTES, LogRotation.DEFAULT_MAX_BACKUPS);
    }

    public OsProcessRunner(long maxLogFileBytes, int maxLogBackups) {
        if (maxLogFileBytes <= 0) {
            throw new IllegalArgumentException("maxLogFileBytes must be positive: " + maxLogFileBytes);
        }
        if (maxLogBackups < 0) {
            throw new IllegalArgumentException("maxLogBackups must be non-negative: " + maxLogBackups);
        }
        this.maxLogFileBytes = maxLogFileBytes;
        this.maxLogBackups = maxLogBackups;
    }

    @Override
    public Result<SpawnedProcess, DomainError> spawnDetached(SpawnRequest request) {
        return startProcess(request).map(started ->
            new SpawnedProcess(started.process().pid(), started.startedAt(), started.commandLine())
        );
    }

    @Override
    public Result<RunningProcess, DomainError> spawnAttached(SpawnRequest request) {
        return startProcess(request).map(started -> new OsRunningProcess(
            started.process(), started.startedAt(), started.commandLine()
        ));
    }

    private record StartedProcess(Process process, Instant startedAt, String commandLine) {}

    private static final class OsRunningProcess implements RunningProcess {
        private final Process process;
        private final Instant startedAt;
        private final String commandLine;

        OsRunningProcess(Process process, Instant startedAt, String commandLine) {
            this.process = process;
            this.startedAt = startedAt;
            this.commandLine = commandLine;
        }

        @Override
        public long pid() {
            return process.pid();
        }

        @Override
        public Instant startedAt() {
            return startedAt;
        }

        @Override
        public String commandLine() {
            return commandLine;
        }

        @Override
        public ExitOutcome awaitExit(Optional<Duration> timeout) {
            Objects.requireNonNull(timeout, "timeout must not be null");
            try {
                if (timeout.isEmpty()) {
                    int code = process.waitFor();
                    return new ExitOutcome.Exited(code);
                }
                long millis = Math.max(0L, timeout.get().toMillis());
                boolean exited = process.waitFor(millis, TimeUnit.MILLISECONDS);
                if (!exited) {
                    return ExitOutcome.TimedOut.INSTANCE;
                }
                return new ExitOutcome.Exited(process.exitValue());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ExitOutcome.Interrupted.INSTANCE;
            }
        }
    }

    private Result<StartedProcess, DomainError> startProcess(SpawnRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        if (!Files.isDirectory(request.workingDir())) {
            return Result.err(DomainError.of(
                "WORKING_DIR_NOT_FOUND",
                "Working directory does not exist: " + request.workingDir(),
                Map.of("workingDir", request.workingDir().toString())
            ));
        }

        List<String> effectiveCommand = new ArrayList<>(request.command());
        effectiveCommand.set(0, resolveExecutable(request.command().get(0), request.workingDir()));

        try {
            ensureParentDir(request.stdoutLog());
            ensureParentDir(request.stderrLog());
            rotateLogIfNeeded(request.stdoutLog());
            rotateLogIfNeeded(request.stderrLog());

            ProcessBuilder pb = new ProcessBuilder(effectiveCommand);
            pb.directory(request.workingDir().toFile());
            if (!request.envOverrides().isEmpty()) {
                pb.environment().putAll(request.envOverrides());
            }
            pb.redirectInput(ProcessBuilder.Redirect.from(nullDeviceFile()));
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(request.stdoutLog().toFile()));
            pb.redirectError(ProcessBuilder.Redirect.appendTo(request.stderrLog().toFile()));

            Process process = pb.start();
            ProcessHandle.Info info = process.toHandle().info();
            Instant startedAt = info.startInstant().orElseGet(Instant::now);
            String commandLine = info.commandLine().orElseGet(() -> String.join(" ", effectiveCommand));
            return Result.ok(new StartedProcess(process, startedAt, commandLine));
        } catch (IOException e) {
            return Result.err(DomainError.of(
                "PROCESS_SPAWN_ERROR",
                "Failed to spawn process '" + effectiveCommand.get(0) + "': " + e.getMessage(),
                Map.of("executable", effectiveCommand.get(0), "workingDir", request.workingDir().toString())
            ));
        }
    }

    private void rotateLogIfNeeded(Path activeLog) {
        if (maxLogBackups == 0 || !Files.isRegularFile(activeLog)) {
            return;
        }
        try {
            long size = Files.size(activeLog);
            if (size < maxLogFileBytes) {
                return;
            }
            Set<Integer> existingBackups = new HashSet<>();
            for (int gen = 1; gen <= maxLogBackups; gen++) {
                if (Files.exists(backupPath(activeLog, gen))) {
                    existingBackups.add(gen);
                }
            }
            LogRotation.RotationPlan plan = LogRotation.plan(size, maxLogFileBytes, maxLogBackups, existingBackups);
            if (plan instanceof LogRotation.RotationPlan.Rotate(List<LogRotation.Step> steps)) {
                for (LogRotation.Step step : steps) {
                    switch (step) {
                        case LogRotation.Step.Delete(int gen) -> Files.deleteIfExists(backupPath(activeLog, gen));
                        case LogRotation.Step.Rename(int fromGen, int toGen) -> Files.move(
                            generationPath(activeLog, fromGen),
                            generationPath(activeLog, toGen),
                            StandardCopyOption.REPLACE_EXISTING
                        );
                    }
                }
            }
        } catch (IOException ignored) {
            // Best-effort rotation: never fail Process startup if an external lock blocks rename.
        }
    }

    private static Path generationPath(Path activeLog, int generation) {
        return generation == 0 ? activeLog : backupPath(activeLog, generation);
    }

    private static Path backupPath(Path activeLog, int generation) {
        Path fileName = activeLog.getFileName();
        String rotatedName = (fileName == null ? activeLog.toString() : fileName.toString()) + "." + generation;
        Path parent = activeLog.getParent();
        return parent == null ? Path.of(rotatedName) : parent.resolve(rotatedName);
    }

    @Override
    public Result<Optional<ObservedProcess>, DomainError> inspect(long pid) {
        if (pid <= 0) {
            return Result.ok(Optional.empty());
        }
        Optional<ProcessHandle> handleOpt = ProcessHandle.of(pid);
        if (handleOpt.isEmpty() || !handleOpt.get().isAlive()) {
            return Result.ok(Optional.empty());
        }
        ProcessHandle handle = handleOpt.get();
        ProcessHandle.Info info = handle.info();
        List<String> arguments = info.arguments().map(Arrays::asList).orElse(List.of());
        Optional<String> executable = info.command();
        Optional<String> commandLine = info.commandLine().or(() -> executable.map(exe ->
            arguments.isEmpty() ? exe : exe + " " + String.join(" ", arguments)
        ));

        List<ParentProcess> parentChain = collectParents(handle);
        return Result.ok(Optional.of(new ObservedProcess(
            handle.pid(),
            true,
            info.startInstant(),
            commandLine,
            arguments,
            parentChain,
            Optional.empty(),
            executable
        )));
    }

    @Override
    public boolean isAlive(long pid) {
        return pid > 0 && ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    @Override
    public Map<Long, Long> snapshotRssBytes() {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> cmd = isWindows
            ? List.of("tasklist", "/FO", "CSV", "/NH")
            : List.of("ps", "-eo", "pid=,rss=");
        Optional<String> out = runCommandQuiet(cmd, RSS_COMMAND_TIMEOUT_SECONDS);
        if (out.isEmpty()) {
            return Map.of();
        }
        return isWindows
            ? OsRssParser.parseWindowsTasklistCsv(out.get())
            : OsRssParser.parsePosixPsRss(out.get());
    }

    @Override
    public Map<Long, ProcessMemory> snapshotProcessMemory() {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (osName.contains("win")) {
            List<String> psCmd = List.of(
                "powershell",
                "-NoProfile",
                "-NonInteractive",
                "-Command",
                "Get-Process | ForEach-Object { '{0},{1},{2}' -f $_.Id, $_.WorkingSet64, $_.PrivateMemorySize64 }"
            );
            Optional<String> psOut = runCommandQuiet(psCmd, RSS_COMMAND_TIMEOUT_SECONDS);
            if (psOut.isPresent()) {
                Map<Long, ProcessMemory> parsed = OsRssParser.parseWindowsPowerShellMemory(psOut.get());
                if (!parsed.isEmpty()) {
                    return parsed;
                }
            }
            return ProcessRunner.super.snapshotProcessMemory();
        }
        if (osName.contains("linux")) {
            Map<Long, Long> rssMap = snapshotRssBytes();
            if (rssMap.isEmpty()) {
                return Map.of();
            }
            Map<Long, ProcessMemory> result = new LinkedHashMap<>(rssMap.size());
            for (Map.Entry<Long, Long> entry : rssMap.entrySet()) {
                long pid = entry.getKey();
                long rss = entry.getValue();
                Optional<Long> priv = readLinuxPrivateBytes(pid);
                result.put(pid, new ProcessMemory(Optional.of(rss), priv));
            }
            return Collections.unmodifiableMap(result);
        }
        return ProcessRunner.super.snapshotProcessMemory();
    }

    private static Optional<Long> readLinuxPrivateBytes(long pid) {
        Path statusPath = Path.of("/proc", Long.toString(pid), "status");
        try {
            if (!Files.isReadable(statusPath)) {
                return Optional.empty();
            }
            String content = Files.readString(statusPath, StandardCharsets.UTF_8);
            return OsRssParser.parseLinuxProcStatus(content).privateBytes();
        } catch (IOException | SecurityException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<HostMemory> snapshotHostMemory() {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (osName.contains("linux")) {
            Path meminfo = Path.of("/proc/meminfo");
            try {
                if (Files.isReadable(meminfo)) {
                    Optional<HostMemory> parsed = OsRssParser.parseLinuxMeminfo(Files.readString(meminfo, StandardCharsets.UTF_8));
                    if (parsed.isPresent()) {
                        return parsed;
                    }
                }
            } catch (IOException | SecurityException ignored) {
                // Fall back to OperatingSystemMXBean below.
            }
        }

        OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
        if (bean instanceof com.sun.management.OperatingSystemMXBean sunOs) {
            long totalPhys = sunOs.getTotalMemorySize();
            if (totalPhys <= 0L) {
                return Optional.empty();
            }
            long freePhys = sunOs.getFreeMemorySize();
            Optional<Long> availPhys = freePhys >= 0L ? Optional.of(freePhys) : Optional.empty();
            if (osName.contains("win")) {
                // On Windows HotSpot, TotalSwapSpaceSize/FreeSwapSpaceSize report MEMORYSTATUSEX
                // ullTotalPageFile (Commit Limit) and ullAvailPageFile (Commit Available).
                long commitLimit = sunOs.getTotalSwapSpaceSize();
                long commitAvail = sunOs.getFreeSwapSpaceSize();
                Optional<Long> limitOpt = commitLimit > 0L ? Optional.of(commitLimit) : Optional.empty();
                Optional<Long> committedOpt = (commitLimit > 0L && commitAvail >= 0L)
                    ? Optional.of(Math.max(0L, commitLimit - commitAvail))
                    : Optional.empty();
                return Optional.of(new HostMemory(totalPhys, availPhys, limitOpt, committedOpt));
            }
            return Optional.of(new HostMemory(totalPhys, availPhys, Optional.empty(), Optional.empty()));
        }
        return Optional.empty();
    }

    @Override
    public Optional<Long> currentPid() {
        return Optional.of(ProcessHandle.current().pid());
    }

    @Override
    public Result<String, DomainError> runJvmGc(long pid, Duration timeout) {
        Objects.requireNonNull(timeout, "timeout must not be null");
        if (pid <= 0) {
            return Result.err(DomainError.of(
                "JVM_GC_INVALID_PID",
                "PID must be positive: " + pid,
                Map.of("pid", Long.toString(pid))
            ));
        }
        if (pid == ProcessHandle.current().pid()) {
            System.gc();
            return Result.ok("System.gc() requested");
        }
        String jcmdExe = resolveJcmdExecutable();
        List<String> cmd = List.of(jcmdExe, Long.toString(pid), "GC.run");
        long timeoutSeconds = Math.max(1L, timeout.toSeconds());
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            process = pb.start();
            Process proc = process;
            CompletableFuture<byte[]> outputFuture = CompletableFuture.supplyAsync(() -> {
                try {
                    return proc.getInputStream().readAllBytes();
                } catch (IOException ignored) {
                    return new byte[0];
                }
            });
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return Result.err(DomainError.of(
                    "JVM_GC_TIMEOUT",
                    "Timed out waiting for 'jcmd " + pid + " GC.run' after " + timeoutSeconds + "s",
                    Map.of("pid", Long.toString(pid))
                ));
            }
            byte[] bytes = outputFuture.get(1, TimeUnit.SECONDS);
            String out = new String(bytes, StandardCharsets.UTF_8).trim();
            if (process.exitValue() != 0) {
                return Result.err(DomainError.of(
                    "JVM_GC_FAILED",
                    out.isEmpty() ? "jcmd exited with code " + process.exitValue() : out,
                    Map.of("pid", Long.toString(pid), "exitCode", Integer.toString(process.exitValue()))
                ));
            }
            return Result.ok(out.isEmpty() ? "GC.run completed" : out);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return Result.err(DomainError.of(
                "JVM_GC_INTERRUPTED",
                "Interrupted while running jcmd GC.run for PID " + pid,
                Map.of("pid", Long.toString(pid))
            ));
        } catch (IOException e) {
            return Result.err(DomainError.of(
                "JVM_GC_UNAVAILABLE",
                "Failed to launch '" + jcmdExe + "': " + e.getMessage(),
                Map.of("pid", Long.toString(pid), "executable", jcmdExe)
            ));
        } catch (ExecutionException | TimeoutException e) {
            if (process != null) {
                process.destroyForcibly();
            }
            return Result.err(DomainError.of(
                "JVM_GC_FAILED",
                "Failed reading jcmd output for PID " + pid + ": " + e.getMessage(),
                Map.of("pid", Long.toString(pid))
            ));
        }
    }

    private static String resolveJcmdExecutable() {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        String jcmdName = isWindows ? "jcmd.exe" : "jcmd";
        Optional<String> currentJava = ProcessHandle.current().info().command();
        if (currentJava.isPresent()) {
            Path javaPath = Path.of(currentJava.get()).toAbsolutePath().normalize();
            Path parent = javaPath.getParent();
            if (parent != null) {
                Path sibling = parent.resolve(jcmdName);
                if (Files.isRegularFile(sibling)) {
                    return sibling.toString();
                }
            }
        }
        String javaHome = System.getProperty("java.home");
        if (javaHome != null && !javaHome.isBlank()) {
            Path fromHome = Path.of(javaHome, "bin", jcmdName);
            if (Files.isRegularFile(fromHome)) {
                return fromHome.toString();
            }
        }
        return jcmdName;
    }

    private static Optional<String> runCommandQuiet(List<String> command, long timeoutSeconds) {
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            process = pb.start();
            Process proc = process;
            CompletableFuture<byte[]> outputFuture = CompletableFuture.supplyAsync(() -> {
                try {
                    return proc.getInputStream().readAllBytes();
                } catch (IOException ignored) {
                    return new byte[0];
                }
            });
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return Optional.empty();
            }
            if (process.exitValue() != 0) {
                return Optional.empty();
            }
            byte[] bytes = outputFuture.get(1, TimeUnit.SECONDS);
            return Optional.of(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return Optional.empty();
        } catch (IOException | ExecutionException | TimeoutException ignored) {
            if (process != null) {
                process.destroyForcibly();
            }
            return Optional.empty();
        }
    }

    @Override
    public Result<Unit, DomainError> stopTree(long pid, Duration gracefulTimeout) {
        Objects.requireNonNull(gracefulTimeout, "gracefulTimeout must not be null");
        if (pid <= 0) {
            return Result.ok(Unit.VALUE);
        }
        Optional<ProcessHandle> rootOpt = ProcessHandle.of(pid);
        if (rootOpt.isEmpty() || !rootOpt.get().isAlive()) {
            return Result.ok(Unit.VALUE);
        }
        ProcessHandle root = rootOpt.get();
        List<ProcessHandle> descendants = new ArrayList<>(root.descendants().toList());
        Collections.reverse(descendants);

        for (ProcessHandle child : descendants) {
            if (child.isAlive()) {
                child.destroy();
            }
        }
        root.destroy();

        List<ProcessHandle> allHandles = new ArrayList<>(descendants.size() + 1);
        allHandles.addAll(descendants);
        allHandles.add(root);

        if (!waitForAllExit(allHandles, gracefulTimeout)) {
            if (Thread.currentThread().isInterrupted()) {
                return Result.err(DomainError.of(
                    "PROCESS_STOP_INTERRUPTED",
                    "Interrupted while stopping process PID " + pid,
                    Map.of("pid", Long.toString(pid))
                ));
            }
            List<ProcessHandle> latestDescendants = new ArrayList<>(root.descendants().toList());
            Collections.reverse(latestDescendants);
            Set<Long> seenPids = new HashSet<>();
            for (ProcessHandle h : allHandles) {
                seenPids.add(h.pid());
            }
            for (ProcessHandle child : latestDescendants) {
                if (seenPids.add(child.pid())) {
                    allHandles.add(child);
                }
            }
            for (ProcessHandle handle : allHandles) {
                if (handle.isAlive()) {
                    handle.destroyForcibly();
                }
            }
            waitForAllExit(allHandles, FORCE_KILL_WAIT);
            if (Thread.currentThread().isInterrupted()) {
                return Result.err(DomainError.of(
                    "PROCESS_STOP_INTERRUPTED",
                    "Interrupted while force-stopping process PID " + pid,
                    Map.of("pid", Long.toString(pid))
                ));
            }
        }

        List<String> survivingPids = allHandles.stream()
            .filter(ProcessHandle::isAlive)
            .map(h -> Long.toString(h.pid()))
            .toList();
        if (!survivingPids.isEmpty()) {
            return Result.err(DomainError.of(
                "PROCESS_STOP_FAILED",
                "Process PID " + pid + " (or descendant) remained alive after termination attempt: " + String.join(", ", survivingPids),
                Map.of("pid", Long.toString(pid), "survivingPids", String.join(",", survivingPids))
            ));
        }
        return Result.ok(Unit.VALUE);
    }

    private static List<ParentProcess> collectParents(ProcessHandle handle) {
        List<ParentProcess> chain = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        visited.add(handle.pid());
        Optional<ProcessHandle> cursor = handle.parent();
        while (cursor.isPresent() && chain.size() < MAX_PARENT_DEPTH) {
            ProcessHandle parent = cursor.get();
            if (!visited.add(parent.pid())) {
                break;
            }
            ProcessHandle.Info pInfo = parent.info();
            chain.add(new ParentProcess(parent.pid(), pInfo.commandLine(), pInfo.command()));
            cursor = parent.parent();
        }
        return chain;
    }

    private static boolean waitForAllExit(List<ProcessHandle> handles, Duration timeout) {
        if (timeout.isNegative() || timeout.isZero()) {
            return handles.stream().noneMatch(ProcessHandle::isAlive);
        }
        List<CompletableFuture<ProcessHandle>> futures = handles.stream()
            .filter(ProcessHandle::isAlive)
            .map(ProcessHandle::onExit)
            .toList();
        if (futures.isEmpty()) {
            return true;
        }
        try {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .get(Math.max(1L, timeout.toNanos()), TimeUnit.NANOSECONDS);
            return true;
        } catch (TimeoutException e) {
            return handles.stream().noneMatch(ProcessHandle::isAlive);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            return handles.stream().noneMatch(ProcessHandle::isAlive);
        }
    }

    private static String resolveExecutable(String rawExe, Path workingDir) {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        if (Path.of(rawExe).isAbsolute()) {
            return resolveWindowsExt(Path.of(rawExe), isWindows).map(Path::toString).orElse(rawExe);
        }
        if (rawExe.contains("/") || rawExe.contains("\\")) {
            Path resolved = workingDir.resolve(rawExe).normalize();
            return resolveWindowsExt(resolved, isWindows).map(Path::toString).orElse(resolved.toString());
        }
        Path candidateInWorkingDir = workingDir.resolve(rawExe).normalize();
        Optional<Path> found = resolveWindowsExt(candidateInWorkingDir, isWindows);
        if (found.isPresent()) {
            return found.get().toString();
        }
        return rawExe;
    }

    static Optional<Path> resolveWindowsExt(Path base, boolean isWindows) {
        if (!isWindows) {
            return Files.isRegularFile(base) ? Optional.of(base) : Optional.empty();
        }
        Path fileNamePath = base.getFileName();
        if (fileNamePath == null) {
            return Files.isRegularFile(base) ? Optional.of(base) : Optional.empty();
        }
        String fileName = fileNamePath.toString().toLowerCase(Locale.ROOT);
        boolean hasWinExecExt = fileName.endsWith(".exe") || fileName.endsWith(".cmd")
            || fileName.endsWith(".bat") || fileName.endsWith(".com");
        if (hasWinExecExt) {
            return Files.isRegularFile(base) ? Optional.of(base) : Optional.empty();
        }
        for (String ext : List.of(".exe", ".cmd", ".bat", ".com")) {
            Path withExt = base.resolveSibling(fileNamePath + ext);
            if (Files.isRegularFile(withExt)) {
                return Optional.of(withExt);
            }
        }
        return Files.isRegularFile(base) ? Optional.of(base) : Optional.empty();
    }

    private static void ensureParentDir(Path file) throws IOException {
        Path parent = file.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
    }

    private static File nullDeviceFile() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return new File(os.contains("win") ? "NUL" : "/dev/null");
    }
}
