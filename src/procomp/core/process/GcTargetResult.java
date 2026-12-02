package procomp.core.process;

import java.util.Objects;
import java.util.Optional;

/**
 * Pure immutable outcome of requesting a JVM garbage collection ({@code jcmd <pid> GC.run}
 * or in-process {@code System.gc()}) on a single Service, Gateway, or procomp target.
 */
public record GcTargetResult(
    String target,
    TargetKind kind,
    Disposition disposition,
    Optional<Long> pid,
    Optional<String> detail
) {
    public enum TargetKind {
        SERVICE,
        GATEWAY,
        PROCOMP
    }

    public enum Disposition {
        RAN,
        SKIPPED_NOT_RUNNING,
        SKIPPED_NON_JVM,
        FAILED
    }

    public GcTargetResult {
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("target must be non-blank");
        }
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(disposition, "disposition must not be null");
        Objects.requireNonNull(pid, "pid must not be null");
        Objects.requireNonNull(detail, "detail must not be null");
    }

    public static GcTargetResult ran(String target, TargetKind kind, long pid) {
        return new GcTargetResult(target, kind, Disposition.RAN, Optional.of(pid), Optional.empty());
    }

    public static GcTargetResult skippedNotRunning(String target, TargetKind kind) {
        return new GcTargetResult(target, kind, Disposition.SKIPPED_NOT_RUNNING, Optional.empty(), Optional.empty());
    }

    public static GcTargetResult skippedNonJvm(String target, TargetKind kind, long pid) {
        return new GcTargetResult(target, kind, Disposition.SKIPPED_NON_JVM, Optional.of(pid), Optional.empty());
    }

    public static GcTargetResult failed(String target, TargetKind kind, long pid, String detail) {
        Objects.requireNonNull(detail, "detail must not be null");
        return new GcTargetResult(target, kind, Disposition.FAILED, Optional.of(pid), Optional.of(detail));
    }
}
