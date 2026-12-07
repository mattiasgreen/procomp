package procomp.core.common;

import java.util.Objects;

/**
 * Type-level confidentiality wrapper: never exposes its inner value via {@link #toString()}.
 * Call {@link #reveal()} strictly at I/O adapter boundaries (banned in diagnostics/logging by ArchUnit).
 */
public record Secret<T>(T value) {
    public Secret {
        Objects.requireNonNull(value, "value");
    }

    public T reveal() {
        return value;
    }

    @Override
    public String toString() {
        return "[REDACTED]";
    }
}
