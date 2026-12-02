package procomp.core.process;

import java.util.Objects;
import java.util.Optional;

/**
 * Pure immutable snapshot of the host machine's physical RAM and virtual commit capacity.
 */
public record HostMemory(
    long totalPhysicalBytes,
    Optional<Long> availablePhysicalBytes,
    Optional<Long> commitLimitBytes,
    Optional<Long> systemCommittedBytes
) {
    public HostMemory {
        if (totalPhysicalBytes <= 0L) {
            throw new IllegalArgumentException("totalPhysicalBytes must be positive: " + totalPhysicalBytes);
        }
        Objects.requireNonNull(availablePhysicalBytes, "availablePhysicalBytes must not be null");
        Objects.requireNonNull(commitLimitBytes, "commitLimitBytes must not be null");
        Objects.requireNonNull(systemCommittedBytes, "systemCommittedBytes must not be null");
        if (availablePhysicalBytes.isPresent() && availablePhysicalBytes.get() < 0L) {
            throw new IllegalArgumentException("availablePhysicalBytes must be non-negative");
        }
        if (commitLimitBytes.isPresent() && commitLimitBytes.get() < 0L) {
            throw new IllegalArgumentException("commitLimitBytes must be non-negative");
        }
        if (systemCommittedBytes.isPresent() && systemCommittedBytes.get() < 0L) {
            throw new IllegalArgumentException("systemCommittedBytes must be non-negative");
        }
    }

    public Optional<Long> commitAvailableBytes() {
        if (commitLimitBytes.isPresent() && systemCommittedBytes.isPresent()) {
            return Optional.of(Math.max(0L, commitLimitBytes.get() - systemCommittedBytes.get()));
        }
        return Optional.empty();
    }
}
