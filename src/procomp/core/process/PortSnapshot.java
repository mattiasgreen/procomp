package procomp.core.process;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable batch port scan snapshot tracking which ports were scanned alongside any discovered
 * listeners, distinguishing "scanned and free" from "not included in the snapshot".
 */
public record PortSnapshot(Set<Integer> scannedPorts, Map<Integer, PortBinding> listeners) {

    public static final PortSnapshot NONE = new PortSnapshot(Set.of(), Map.of());

    public PortSnapshot {
        scannedPorts = Set.copyOf(Objects.requireNonNull(scannedPorts, "scannedPorts must not be null"));
        listeners = Map.copyOf(Objects.requireNonNull(listeners, "listeners must not be null"));
    }

    public boolean covers(int port) {
        return scannedPorts.contains(port);
    }

    public Optional<PortBinding> listenerOn(int port) {
        return Optional.ofNullable(listeners.get(port));
    }
}
