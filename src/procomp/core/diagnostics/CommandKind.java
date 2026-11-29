package procomp.core.diagnostics;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Classification of an OS command captured in a Command Record.
 */
public enum CommandKind {
    WORKLOAD("workload"),
    PROBE("probe");

    private final String label;

    CommandKind(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static Optional<CommandKind> fromLabel(String raw) {
        Objects.requireNonNull(raw, "raw must not be null");
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (CommandKind kind : values()) {
            if (kind.label.equals(normalized)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}
