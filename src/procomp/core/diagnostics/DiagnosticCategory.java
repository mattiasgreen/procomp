package procomp.core.diagnostics;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Subsystem category for entries in a Project's Diagnostic Log.
 */
public enum DiagnosticCategory {
    SESSION("session"),
    CONFIG("config"),
    DISCOVERY("discovery"),
    PROCESS("process"),
    BUILD("build"),
    ROUTING("routing"),
    GATEWAY("gateway"),
    STATE("state"),
    WEB("web"),
    GIT("git");

    private final String label;

    DiagnosticCategory(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static Optional<DiagnosticCategory> fromLabel(String raw) {
        Objects.requireNonNull(raw, "raw must not be null");
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (DiagnosticCategory category : values()) {
            if (category.label.equals(normalized)) {
                return Optional.of(category);
            }
        }
        return Optional.empty();
    }
}
