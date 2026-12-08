package procomp.core.common;

import java.util.Objects;

/**
 * Type-level PII wrapper: {@link #toString()} always returns a deterministic masked representation.
 */
public record Pii<T>(T value) {
    public Pii {
        Objects.requireNonNull(value, "value");
    }

    public T raw() {
        return value;
    }

    @Override
    public String toString() {
        String s = String.valueOf(value);
        if (s.length() <= 2) {
            return "***";
        }
        return s.charAt(0) + "***" + s.charAt(s.length() - 1);
    }
}
