package procomp.core.process;

import java.time.Instant;
import java.util.Objects;

/**
 * Complete immutable snapshot of inputs gathered by shell for pure Discovery classification.
 */
public record DiscoveryInput(
    ProcessTarget target,
    DiscoveryEvidence evidence,
    Instant now
) {
    public DiscoveryInput {
        Objects.requireNonNull(target, "target must not be null");
        Objects.requireNonNull(evidence, "evidence must not be null");
        Objects.requireNonNull(now, "now must not be null");
    }
}
