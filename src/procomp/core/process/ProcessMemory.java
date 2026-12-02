package procomp.core.process;

import java.util.Objects;
import java.util.Optional;

/**
 * Pure immutable snapshot of an OS process's memory usage:
 * Resident Set Size (RSS / Working Set) and Private/Committed Bytes.
 */
public record ProcessMemory(
    Optional<Long> rssBytes,
    Optional<Long> privateBytes
) {
    public static final ProcessMemory EMPTY = new ProcessMemory(Optional.empty(), Optional.empty());

    public ProcessMemory {
        Objects.requireNonNull(rssBytes, "rssBytes must not be null");
        Objects.requireNonNull(privateBytes, "privateBytes must not be null");
        if (rssBytes.isPresent() && rssBytes.get() < 0L) {
            throw new IllegalArgumentException("rssBytes must be non-negative: " + rssBytes.get());
        }
        if (privateBytes.isPresent() && privateBytes.get() < 0L) {
            throw new IllegalArgumentException("privateBytes must be non-negative: " + privateBytes.get());
        }
    }

    public static ProcessMemory ofRss(long rssBytes) {
        return new ProcessMemory(Optional.of(rssBytes), Optional.empty());
    }

    public static ProcessMemory of(long rssBytes, long privateBytes) {
        return new ProcessMemory(Optional.of(rssBytes), Optional.of(privateBytes));
    }

    public boolean isEmpty() {
        return rssBytes.isEmpty() && privateBytes.isEmpty();
    }
}
