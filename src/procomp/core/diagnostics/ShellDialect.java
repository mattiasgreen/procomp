package procomp.core.diagnostics;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Target rendering dialect for copy-pasteable Command Record shell translation.
 */
public enum ShellDialect {
    POWERSHELL("powershell"),
    BASH("bash"),
    RAW("raw");

    private final String label;

    ShellDialect(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static ShellDialect forOsName(String osName) {
        Objects.requireNonNull(osName, "osName must not be null");
        return osName.toLowerCase(Locale.ROOT).contains("win") ? POWERSHELL : BASH;
    }

    public static Optional<ShellDialect> fromCli(String raw) {
        Objects.requireNonNull(raw, "raw must not be null");
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "ps", "pwsh", "powershell" -> Optional.of(POWERSHELL);
            case "sh", "bash", "posix" -> Optional.of(BASH);
            case "raw" -> Optional.of(RAW);
            default -> Optional.empty();
        };
    }
}
