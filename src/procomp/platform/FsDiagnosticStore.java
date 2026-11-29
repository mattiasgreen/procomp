package procomp.platform;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.common.Unit;
import procomp.core.diagnostics.DiagnosticCodec;
import procomp.core.diagnostics.DiagnosticEvent;
import procomp.shell.ports.DiagnosticStore;
import procomp.shell.ports.StateStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Cross-platform filesystem {@link DiagnosticStore} persisting NDJSON to
 * {@code <state-dir>/<project>/diagnostics.jsonl} with size-based rotation (10 MB × 5 files = 50 MB),
 * in-process and cross-process locking, and best-effort non-fatal appends.
 */
public final class FsDiagnosticStore implements DiagnosticStore {

    public static final long DEFAULT_MAX_FILE_BYTES = 10L * 1024 * 1024;
    public static final int DEFAULT_MAX_FILES = 5;
    private static final String FILE_NAME = "diagnostics.jsonl";
    private static final String LOCK_FILE_NAME = "diagnostics.lock";
    private static final int LOCK_MAX_ATTEMPTS = 10;

    private final StateStore stateStore;
    private final long maxFileBytes;
    private final int maxFiles;
    private final ConcurrentHashMap<Path, ReentrantReadWriteLock> projectLocks = new ConcurrentHashMap<>();

    public FsDiagnosticStore(StateStore stateStore) {
        this(stateStore, DEFAULT_MAX_FILE_BYTES, DEFAULT_MAX_FILES);
    }

    public FsDiagnosticStore(StateStore stateStore, long maxFileBytes, int maxFiles) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        if (maxFileBytes <= 0) {
            throw new IllegalArgumentException("maxFileBytes must be positive");
        }
        if (maxFiles < 1) {
            throw new IllegalArgumentException("maxFiles must be at least 1");
        }
        this.maxFileBytes = maxFileBytes;
        this.maxFiles = maxFiles;
    }

    @Override
    public Result<Unit, DomainError> append(String projectName, DiagnosticEvent event) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        Objects.requireNonNull(event, "event must not be null");
        Path dir;
        try {
            dir = stateStore.projectStateDir(projectName);
        } catch (RuntimeException e) {
            return Result.err(DomainError.of("DIAG_WRITE_ERROR", "Invalid project state dir: " + e.getMessage()));
        }

        ReentrantReadWriteLock rwLock = lockFor(dir);
        rwLock.writeLock().lock();
        try {
            Files.createDirectories(dir);
            Path lockFile = dir.resolve(LOCK_FILE_NAME);
            Path activeFile = dir.resolve(FILE_NAME);
            byte[] payload = (DiagnosticCodec.toJsonLine(event) + "\n").getBytes(StandardCharsets.UTF_8);

            try (FileChannel lockChannel = FileChannel.open(
                lockFile,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE
            )) {
                Optional<FileLock> fileLockOpt = acquireLockWithRetry(lockChannel);
                if (fileLockOpt.isEmpty()) {
                    return Result.err(DomainError.of("DIAG_LOCK_ERROR", "Could not acquire diagnostic log lock"));
                }
                FileLock fileLock = fileLockOpt.get();
                try {
                    if (Files.isRegularFile(activeFile) && Files.size(activeFile) + payload.length > maxFileBytes) {
                        rotateFiles(dir);
                    }
                    try (FileChannel out = FileChannel.open(
                        activeFile,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.APPEND
                    )) {
                        ByteBuffer buf = ByteBuffer.wrap(payload);
                        while (buf.hasRemaining()) {
                            out.write(buf);
                        }
                    }
                } finally {
                    fileLock.release();
                }
            }
            return Result.ok(Unit.VALUE);
        } catch (IOException | RuntimeException e) {
            return Result.err(DomainError.of(
                "DIAG_WRITE_ERROR",
                "Failed writing Diagnostic Log: " + e.getMessage(),
                Map.of("project", projectName)
            ));
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    @Override
    public Result<List<DiagnosticEvent>, DomainError> readRecent(String projectName, DiagnosticQuery query) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        Objects.requireNonNull(query, "query must not be null");
        Path dir = stateStore.projectStateDir(projectName);
        ReentrantReadWriteLock rwLock = lockFor(dir);
        rwLock.readLock().lock();
        try {
            if (!Files.isDirectory(dir)) {
                return Result.ok(List.of());
            }
            List<Path> orderedFiles = orderedLogFiles(dir);
            List<DiagnosticEvent> matched = new ArrayList<>();
            for (Path file : orderedFiles) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (String line : lines) {
                    if (line.isBlank()) {
                        continue;
                    }
                    Result<DiagnosticEvent, DomainError> parsed = DiagnosticCodec.fromJsonLine(line);
                    if (parsed instanceof Result.Ok<DiagnosticEvent, DomainError>(DiagnosticEvent event)
                        && query.matches(event)) {
                        matched.add(event);
                    }
                }
            }
            if (!query.all() && query.limit() > 0 && matched.size() > query.limit()) {
                matched = matched.subList(matched.size() - query.limit(), matched.size());
            }
            return Result.ok(List.copyOf(matched));
        } catch (IOException e) {
            return Result.err(DomainError.of(
                "DIAG_READ_ERROR",
                "Failed reading Diagnostic Log: " + e.getMessage(),
                Map.of("project", projectName)
            ));
        } finally {
            rwLock.readLock().unlock();
        }
    }

    private void rotateFiles(Path dir) throws IOException {
        if (maxFiles <= 1) {
            Files.deleteIfExists(dir.resolve(FILE_NAME));
            return;
        }
        Path oldest = rotatedFile(dir, maxFiles - 1);
        Files.deleteIfExists(oldest);
        for (int i = maxFiles - 2; i >= 1; i--) {
            Path src = rotatedFile(dir, i);
            if (Files.isRegularFile(src)) {
                moveReplacing(src, rotatedFile(dir, i + 1));
            }
        }
        Path active = dir.resolve(FILE_NAME);
        if (Files.isRegularFile(active)) {
            moveReplacing(active, rotatedFile(dir, 1));
        }
    }

    private List<Path> orderedLogFiles(Path dir) {
        List<Path> files = new ArrayList<>(maxFiles);
        for (int i = maxFiles - 1; i >= 1; i--) {
            files.add(rotatedFile(dir, i));
        }
        files.add(dir.resolve(FILE_NAME));
        return files;
    }

    private static Path rotatedFile(Path dir, int index) {
        return dir.resolve("diagnostics." + index + ".jsonl");
    }

    private static void moveReplacing(Path src, Path dst) throws IOException {
        for (int attempt = 1; attempt <= LOCK_MAX_ATTEMPTS; attempt++) {
            try {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (IOException e) {
                if (attempt == LOCK_MAX_ATTEMPTS) {
                    throw e;
                }
                sleepQuietly(10L * attempt);
            }
        }
    }

    private static Optional<FileLock> acquireLockWithRetry(FileChannel channel) throws IOException {
        for (int attempt = 1; attempt <= LOCK_MAX_ATTEMPTS; attempt++) {
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) {
                    return Optional.of(lock);
                }
            } catch (OverlappingFileLockException ignored) {
                // Another thread/handle in the same JVM briefly holds the channel lock.
            }
            sleepQuietly(10L * attempt);
        }
        return Optional.empty();
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private ReentrantReadWriteLock lockFor(Path dir) {
        return projectLocks.computeIfAbsent(dir.toAbsolutePath().normalize(), _ -> new ReentrantReadWriteLock());
    }
}
