package procomp.core.process;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Sealed observed lifecycle state for a local Service or Gateway Process.
 * Makes illegal {@link Ownership} x {@link ProcessLifecycleState} x {@link HealthStatus}
 * combinations unrepresentable: {@link HealthStatus} exists only on {@code RUNNING} variants.
 */
public sealed interface ProcessState
    permits ProcessState.Stopped, ProcessState.Managed, ProcessState.Unmanaged, ProcessState.Conflict {

    Ownership ownership();

    ProcessLifecycleState lifecycle();

    Optional<HealthStatus> health();

    Optional<String> provenance();

    Optional<Long> pid();

    Optional<Instant> startedAt();

    boolean stale();

    Optional<ObservedProcess> process();

    /**
     * No active process and no live managed record.
     */
    record Stopped() implements ProcessState {
        public static final Stopped INSTANCE = new Stopped();

        @Override
        public Ownership ownership() {
            return Ownership.NONE;
        }

        @Override
        public ProcessLifecycleState lifecycle() {
            return ProcessLifecycleState.STOPPED;
        }

        @Override
        public Optional<HealthStatus> health() {
            return Optional.empty();
        }

        @Override
        public Optional<String> provenance() {
            return Optional.empty();
        }

        @Override
        public Optional<Long> pid() {
            return Optional.empty();
        }

        @Override
        public Optional<Instant> startedAt() {
            return Optional.empty();
        }

        @Override
        public boolean stale() {
            return false;
        }

        @Override
        public Optional<ObservedProcess> process() {
            return Optional.empty();
        }
    }

    /**
     * Process owned and tracked by procomp.
     */
    sealed interface Managed extends ProcessState
        permits Managed.Running, Managed.Stopping, Managed.Crashed {

        long managedPid();

        Instant managedStartedAt();

        @Override
        default Ownership ownership() {
            return Ownership.MANAGED;
        }

        @Override
        default Optional<String> provenance() {
            return Optional.of("procomp");
        }

        @Override
        default Optional<Long> pid() {
            return Optional.of(managedPid());
        }

        @Override
        default Optional<Instant> startedAt() {
            return Optional.of(managedStartedAt());
        }

        record Running(
            long managedPid,
            Instant managedStartedAt,
            boolean stale,
            ObservedProcess observedProcess,
            HealthStatus healthStatus
        ) implements Managed {
            public Running {
                if (managedPid <= 0) {
                    throw new IllegalArgumentException("managedPid must be positive: " + managedPid);
                }
                Objects.requireNonNull(managedStartedAt, "managedStartedAt must not be null");
                Objects.requireNonNull(observedProcess, "observedProcess must not be null");
                Objects.requireNonNull(healthStatus, "healthStatus must not be null");
            }

            @Override
            public ProcessLifecycleState lifecycle() {
                return ProcessLifecycleState.RUNNING;
            }

            @Override
            public Optional<HealthStatus> health() {
                return Optional.of(healthStatus);
            }

            @Override
            public Optional<ObservedProcess> process() {
                return Optional.of(observedProcess);
            }
        }

        record Stopping(
            long managedPid,
            Instant managedStartedAt,
            Instant stopRequestedAt,
            ObservedProcess observedProcess
        ) implements Managed {
            public Stopping {
                if (managedPid <= 0) {
                    throw new IllegalArgumentException("managedPid must be positive: " + managedPid);
                }
                Objects.requireNonNull(managedStartedAt, "managedStartedAt must not be null");
                Objects.requireNonNull(stopRequestedAt, "stopRequestedAt must not be null");
                Objects.requireNonNull(observedProcess, "observedProcess must not be null");
            }

            @Override
            public ProcessLifecycleState lifecycle() {
                return ProcessLifecycleState.STOPPING;
            }

            @Override
            public Optional<HealthStatus> health() {
                return Optional.empty();
            }

            @Override
            public boolean stale() {
                return false;
            }

            @Override
            public Optional<ObservedProcess> process() {
                return Optional.of(observedProcess);
            }
        }

        record Crashed(
            long managedPid,
            Instant managedStartedAt
        ) implements Managed {
            public Crashed {
                if (managedPid <= 0) {
                    throw new IllegalArgumentException("managedPid must be positive: " + managedPid);
                }
                Objects.requireNonNull(managedStartedAt, "managedStartedAt must not be null");
            }

            @Override
            public ProcessLifecycleState lifecycle() {
                return ProcessLifecycleState.CRASHED;
            }

            @Override
            public Optional<HealthStatus> health() {
                return Optional.empty();
            }

            @Override
            public boolean stale() {
                return false;
            }

            @Override
            public Optional<ObservedProcess> process() {
                return Optional.empty();
            }
        }
    }

    /**
     * External live process recognized as the Service or Gateway (IDE or shell); never killed by procomp.
     */
    record Unmanaged(
        String source,
        Optional<Long> pid,
        Optional<Instant> startedAt,
        Optional<ObservedProcess> process,
        HealthStatus healthStatus
    ) implements ProcessState {
        public Unmanaged {
            if (source == null || source.isBlank()) {
                throw new IllegalArgumentException("source must be non-blank");
            }
            Objects.requireNonNull(pid, "pid must not be null");
            Objects.requireNonNull(startedAt, "startedAt must not be null");
            Objects.requireNonNull(process, "process must not be null");
            Objects.requireNonNull(healthStatus, "healthStatus must not be null");
        }

        @Override
        public Ownership ownership() {
            return Ownership.UNMANAGED;
        }

        @Override
        public ProcessLifecycleState lifecycle() {
            return ProcessLifecycleState.RUNNING;
        }

        @Override
        public Optional<HealthStatus> health() {
            return Optional.of(healthStatus);
        }

        @Override
        public Optional<String> provenance() {
            return Optional.of(source);
        }

        @Override
        public boolean stale() {
            return false;
        }
    }

    /**
     * Unrelated live process occupying the target port (non-IDE, unhealthy, not Managed).
     */
    record Conflict(
        Optional<Long> pid,
        Optional<Instant> startedAt,
        Optional<ObservedProcess> process
    ) implements ProcessState {
        public Conflict {
            Objects.requireNonNull(pid, "pid must not be null");
            Objects.requireNonNull(startedAt, "startedAt must not be null");
            Objects.requireNonNull(process, "process must not be null");
        }

        @Override
        public Ownership ownership() {
            return Ownership.CONFLICT;
        }

        @Override
        public ProcessLifecycleState lifecycle() {
            return ProcessLifecycleState.RUNNING;
        }

        @Override
        public Optional<HealthStatus> health() {
            return Optional.of(HealthStatus.UNHEALTHY);
        }

        @Override
        public Optional<String> provenance() {
            return Optional.of("unknown");
        }

        @Override
        public boolean stale() {
            return false;
        }
    }
}
