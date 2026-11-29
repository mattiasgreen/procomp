package procomp.core.diagnostics;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure, immutable structured event stored in a Project's Diagnostic Log.
 */
public sealed interface DiagnosticEvent permits
    DiagnosticEvent.SessionStarted,
    DiagnosticEvent.SessionFinished,
    DiagnosticEvent.CommandExecuted,
    DiagnosticEvent.HttpExchange,
    DiagnosticEvent.DiagnosticMessage {

    int SCHEMA_VERSION = 1;

    Instant ts();

    String runId();

    DiagnosticCategory category();

    Optional<String> target();

    default DiagnosticEvent withRunId(String newRunId) {
        Objects.requireNonNull(newRunId, "newRunId must not be null");
        if (runId().equals(newRunId)) {
            return this;
        }
        return switch (this) {
            case SessionStarted s -> new SessionStarted(
                s.ts(), newRunId, s.category(), s.target(), s.modality(), s.invocation(), s.osName(), s.osArch(), s.javaVersion()
            );
            case SessionFinished s -> new SessionFinished(
                s.ts(), newRunId, s.category(), s.target(), s.modality(), s.invocation(), s.statusCode(), s.durationMs(), s.error()
            );
            case CommandExecuted c -> new CommandExecuted(
                c.ts(), newRunId, c.category(), c.target(), c.kind(), c.workingDir(), c.argv(), c.envDisplay(),
                c.stdoutLog(), c.stderrLog(), c.pid(), c.exitCode(), c.durationMs(), c.error()
            );
            case HttpExchange h -> new HttpExchange(
                h.ts(), newRunId, h.category(), h.target(), h.method(), h.url(), h.statusCode(), h.durationMs(), h.error()
            );
            case DiagnosticMessage m -> new DiagnosticMessage(
                m.ts(), newRunId, m.category(), m.target(), m.message(), m.details()
            );
        };
    }

    record SessionStarted(
        Instant ts,
        String runId,
        DiagnosticCategory category,
        Optional<String> target,
        String modality,
        String invocation,
        String osName,
        String osArch,
        String javaVersion
    ) implements DiagnosticEvent {
        public SessionStarted {
            Objects.requireNonNull(ts, "ts must not be null");
            Objects.requireNonNull(runId, "runId must not be null");
            Objects.requireNonNull(category, "category must not be null");
            Objects.requireNonNull(target, "target must not be null");
            Objects.requireNonNull(modality, "modality must not be null");
            Objects.requireNonNull(invocation, "invocation must not be null");
            Objects.requireNonNull(osName, "osName must not be null");
            Objects.requireNonNull(osArch, "osArch must not be null");
            Objects.requireNonNull(javaVersion, "javaVersion must not be null");
        }
    }

    record SessionFinished(
        Instant ts,
        String runId,
        DiagnosticCategory category,
        Optional<String> target,
        String modality,
        String invocation,
        int statusCode,
        long durationMs,
        Optional<String> error
    ) implements DiagnosticEvent {
        public SessionFinished {
            Objects.requireNonNull(ts, "ts must not be null");
            Objects.requireNonNull(runId, "runId must not be null");
            Objects.requireNonNull(category, "category must not be null");
            Objects.requireNonNull(target, "target must not be null");
            Objects.requireNonNull(modality, "modality must not be null");
            Objects.requireNonNull(invocation, "invocation must not be null");
            Objects.requireNonNull(error, "error must not be null");
            durationMs = Math.max(0L, durationMs);
        }
    }

    /**
     * Canonical Command Record capturing an OS command executed by {@code procomp}.
     * {@code envDisplay} holds only safe display values (literals from {@code procomp.json} or
     * {@code <masked:...>} placeholders for {@code .env} and {@code ${env:VAR}} references).
     */
    record CommandExecuted(
        Instant ts,
        String runId,
        DiagnosticCategory category,
        Optional<String> target,
        CommandKind kind,
        Optional<String> workingDir,
        List<String> argv,
        Map<String, String> envDisplay,
        Optional<String> stdoutLog,
        Optional<String> stderrLog,
        Optional<Long> pid,
        Optional<Integer> exitCode,
        long durationMs,
        Optional<String> error
    ) implements DiagnosticEvent {
        public CommandExecuted {
            Objects.requireNonNull(ts, "ts must not be null");
            Objects.requireNonNull(runId, "runId must not be null");
            Objects.requireNonNull(category, "category must not be null");
            Objects.requireNonNull(target, "target must not be null");
            Objects.requireNonNull(kind, "kind must not be null");
            Objects.requireNonNull(workingDir, "workingDir must not be null");
            Objects.requireNonNull(argv, "argv must not be null");
            Objects.requireNonNull(envDisplay, "envDisplay must not be null");
            Objects.requireNonNull(stdoutLog, "stdoutLog must not be null");
            Objects.requireNonNull(stderrLog, "stderrLog must not be null");
            Objects.requireNonNull(pid, "pid must not be null");
            Objects.requireNonNull(exitCode, "exitCode must not be null");
            Objects.requireNonNull(error, "error must not be null");
            argv = List.copyOf(argv);
            envDisplay = Collections.unmodifiableMap(new LinkedHashMap<>(envDisplay));
            durationMs = Math.max(0L, durationMs);
        }
    }

    record HttpExchange(
        Instant ts,
        String runId,
        DiagnosticCategory category,
        Optional<String> target,
        String method,
        String url,
        Optional<Integer> statusCode,
        long durationMs,
        Optional<String> error
    ) implements DiagnosticEvent {
        public HttpExchange {
            Objects.requireNonNull(ts, "ts must not be null");
            Objects.requireNonNull(runId, "runId must not be null");
            Objects.requireNonNull(category, "category must not be null");
            Objects.requireNonNull(target, "target must not be null");
            Objects.requireNonNull(method, "method must not be null");
            Objects.requireNonNull(url, "url must not be null");
            Objects.requireNonNull(statusCode, "statusCode must not be null");
            Objects.requireNonNull(error, "error must not be null");
            durationMs = Math.max(0L, durationMs);
        }
    }

    record DiagnosticMessage(
        Instant ts,
        String runId,
        DiagnosticCategory category,
        Optional<String> target,
        String message,
        Map<String, String> details
    ) implements DiagnosticEvent {
        public DiagnosticMessage {
            Objects.requireNonNull(ts, "ts must not be null");
            Objects.requireNonNull(runId, "runId must not be null");
            Objects.requireNonNull(category, "category must not be null");
            Objects.requireNonNull(target, "target must not be null");
            Objects.requireNonNull(message, "message must not be null");
            Objects.requireNonNull(details, "details must not be null");
            details = Collections.unmodifiableMap(new LinkedHashMap<>(details));
        }
    }
}
