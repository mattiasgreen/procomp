package procomp.core.project;

import java.util.List;
import java.util.Objects;

/**
 * Winning provenance of an overlaid environment variable value, controlling safe display masking.
 */
public sealed interface EnvProvenance permits
    EnvProvenance.ConfigLiteral,
    EnvProvenance.EnvFile,
    EnvProvenance.HostEnvRef {

    /**
     * Value originated from {@code procomp.json} literal or non-secret template expansion.
     */
    enum ConfigLiteral implements EnvProvenance {
        INSTANCE
    }

    /**
     * Value originated from a {@code .env} file and must always be masked.
     */
    enum EnvFile implements EnvProvenance {
        INSTANCE
    }

    /**
     * Value expanded one or more {@code ${env:VAR}} host-environment references and must always be masked.
     */
    record HostEnvRef(List<String> hostVarNames) implements EnvProvenance {
        public HostEnvRef {
            Objects.requireNonNull(hostVarNames, "hostVarNames must not be null");
            hostVarNames = List.copyOf(hostVarNames);
        }
    }

    /**
     * Returns the safe display value for diagnostic logs and shell command rendering.
     */
    default String formatDisplayValue(String resolvedValue) {
        Objects.requireNonNull(resolvedValue, "resolvedValue must not be null");
        return switch (this) {
            case ConfigLiteral _ -> resolvedValue;
            case EnvFile _ -> "<masked:.env>";
            case HostEnvRef(List<String> names) -> names.isEmpty()
                ? "<masked:host-env>"
                : "<masked:host-env:" + String.join(",", names) + ">";
        };
    }

    default boolean isMasked() {
        return !(this instanceof ConfigLiteral);
    }
}
