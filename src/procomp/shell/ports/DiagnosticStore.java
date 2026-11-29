package procomp.shell.ports;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.common.Unit;
import procomp.core.diagnostics.CommandKind;
import procomp.core.diagnostics.DiagnosticCategory;
import procomp.core.diagnostics.DiagnosticEvent;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Persistence port for a Project's structured Diagnostic Log.
 */
public interface DiagnosticStore {

    /**
     * Appends one structured event to the Project's Diagnostic Log (best-effort, thread-safe, cross-process safe).
     */
    Result<Unit, DomainError> append(String projectName, DiagnosticEvent event);

    /**
     * Reads matching Diagnostic Log entries in chronological order (oldest to newest), capped by {@code query.limit()}.
     */
    Result<List<DiagnosticEvent>, DomainError> readRecent(String projectName, DiagnosticQuery query);

    static DiagnosticStore noop() {
        return new DiagnosticStore() {
            @Override
            public Result<Unit, DomainError> append(String projectName, DiagnosticEvent event) {
                return Result.ok(Unit.VALUE);
            }

            @Override
            public Result<List<DiagnosticEvent>, DomainError> readRecent(String projectName, DiagnosticQuery query) {
                return Result.ok(List.of());
            }
        };
    }

    record DiagnosticQuery(
        Optional<Instant> since,
        Optional<DiagnosticCategory> category,
        Optional<String> target,
        boolean commandsOnly,
        boolean includeProbes,
        int limit,
        boolean all
    ) {
        public static final int DEFAULT_LIMIT = 200;
        public static final int DEFAULT_EXPORT_LIMIT = 500;

        public DiagnosticQuery {
            Objects.requireNonNull(since, "since must not be null");
            Objects.requireNonNull(category, "category must not be null");
            Objects.requireNonNull(target, "target must not be null");
            if (limit < 0) {
                throw new IllegalArgumentException("limit must be non-negative");
            }
        }

        public static DiagnosticQuery recentLogs(int limit) {
            return new DiagnosticQuery(Optional.empty(), Optional.empty(), Optional.empty(), false, true, limit, false);
        }

        public static DiagnosticQuery recentCommands(boolean includeProbes, int limit) {
            return new DiagnosticQuery(Optional.empty(), Optional.empty(), Optional.empty(), true, includeProbes, limit, false);
        }

        public boolean matches(DiagnosticEvent event) {
            Objects.requireNonNull(event, "event must not be null");
            if (since.isPresent() && event.ts().isBefore(since.get())) {
                return false;
            }
            if (category.isPresent() && event.category() != category.get()) {
                return false;
            }
            if (target.isPresent()) {
                if (event.target().isEmpty() || !event.target().get().equals(target.get())) {
                    return false;
                }
            }
            if (commandsOnly) {
                if (!(event instanceof DiagnosticEvent.CommandExecuted cmd)) {
                    return false;
                }
                if (!includeProbes && cmd.kind() == CommandKind.PROBE) {
                    return false;
                }
            }
            return true;
        }
    }
}
