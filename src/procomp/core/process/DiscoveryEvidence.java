package procomp.core.process;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Sealed observed evidence gathered by shell for pure Discovery classification.
 * Eliminates ambiguous combinations of Managed records, port listeners, and observed processes.
 */
public sealed interface DiscoveryEvidence
    permits DiscoveryEvidence.ManagedAlive,
        DiscoveryEvidence.PortOccupied,
        DiscoveryEvidence.ManagedDead,
        DiscoveryEvidence.PortFree {

    /**
     * A recorded Managed Process is confirmed alive with matching PID and start time.
     */
    record ManagedAlive(
        ManagedProcessRecord record,
        ObservedProcess process,
        HealthCheck healthCheck,
        Optional<Instant> latestArtifactTimestamp
    ) implements DiscoveryEvidence {
        public ManagedAlive {
            Objects.requireNonNull(record, "record must not be null");
            Objects.requireNonNull(process, "process must not be null");
            Objects.requireNonNull(healthCheck, "healthCheck must not be null");
            Objects.requireNonNull(latestArtifactTimestamp, "latestArtifactTimestamp must not be null");
            if (!DiscoveryEngine.matchesManagedProcess(record, process)) {
                throw new IllegalArgumentException(
                    "process PID " + process.pid() + " does not match managed record PID " + record.pid()
                );
            }
        }
    }

    /**
     * No live Managed Process matched, and an active listener occupies the target port
     * (either with no Managed record on disk or superseding an orphaned dead Managed record).
     */
    record PortOccupied(
        PortBinding listener,
        Optional<ObservedProcess> process,
        HealthCheck healthCheck
    ) implements DiscoveryEvidence {
        public PortOccupied {
            Objects.requireNonNull(listener, "listener must not be null");
            Objects.requireNonNull(process, "process must not be null");
            Objects.requireNonNull(healthCheck, "healthCheck must not be null");
        }
    }

    /**
     * A Managed Process record exists on disk, its recorded PID is no longer alive (or was recycled),
     * and no live process occupies the target port.
     */
    record ManagedDead(ManagedProcessRecord record) implements DiscoveryEvidence {
        public ManagedDead {
            Objects.requireNonNull(record, "record must not be null");
        }
    }

    /**
     * No Managed Process record exists on disk and no live process occupies the target port.
     */
    record PortFree() implements DiscoveryEvidence {
        public static final PortFree INSTANCE = new PortFree();
    }
}
