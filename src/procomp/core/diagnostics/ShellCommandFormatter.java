package procomp.core.diagnostics;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure formatter for ISO-8601 diagnostic timestamps and copy-pasteable OS command shell snippets.
 */
public final class ShellCommandFormatter {

    private static final DateTimeFormatter LOCAL_ISO_MILLIS =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");

    private ShellCommandFormatter() {}

    /**
     * Formats an instant with millisecond precision and local timezone offset (e.g. {@code 2026-11-29T03:54:09.123+01:00}).
     */
    public static String formatLocalTimestamp(Instant ts, ZoneId zone) {
        Objects.requireNonNull(ts, "ts must not be null");
        Objects.requireNonNull(zone, "zone must not be null");
        return LOCAL_ISO_MILLIS.format(ts.truncatedTo(ChronoUnit.MILLIS).atZone(zone));
    }

    /**
     * Translates a {@link DiagnosticEvent.CommandExecuted} Command Record into a copy-pasteable
     * PowerShell, Bash, or Raw snippet (omitting stdout/stderr file redirects).
     */
    public static String formatCommand(DiagnosticEvent.CommandExecuted cmd, ShellDialect dialect) {
        Objects.requireNonNull(cmd, "cmd must not be null");
        Objects.requireNonNull(dialect, "dialect must not be null");
        return switch (dialect) {
            case POWERSHELL -> formatPowerShell(cmd);
            case BASH -> formatBash(cmd);
            case RAW -> formatRaw(cmd);
        };
    }

    /**
     * Renders a single human-readable verbose line for CLI {@code stderr} or {@code procomp diag logs}.
     */
    public static String formatEventLine(DiagnosticEvent event, ZoneId zone, ShellDialect dialect) {
        Objects.requireNonNull(event, "event must not be null");
        Objects.requireNonNull(zone, "zone must not be null");
        Objects.requireNonNull(dialect, "dialect must not be null");

        String ts = formatLocalTimestamp(event.ts(), zone);
        String cat = event.category().label();
        String targetPrefix = event.target()
            .filter(t -> !t.equalsIgnoreCase(cat))
            .map(t -> t + ": ")
            .orElse("");

        return switch (event) {
            case DiagnosticEvent.SessionStarted s ->
                ts + " [" + cat + "] " + s.modality() + " start: " + s.invocation()
                    + " (runId=" + s.runId() + ", os=" + s.osName() + "/" + s.osArch() + ", java=" + s.javaVersion() + ")";
            case DiagnosticEvent.SessionFinished s ->
                ts + " [" + cat + "] " + s.modality() + " finish: " + s.invocation()
                    + " -> status=" + s.statusCode() + " (" + s.durationMs() + "ms)"
                    + s.error().map(e -> " error=" + e).orElse("");
            case DiagnosticEvent.CommandExecuted c -> formatCommandVerboseLine(ts, cat, targetPrefix, c, dialect);
            case DiagnosticEvent.HttpExchange h ->
                ts + " [" + cat + "] " + targetPrefix + h.method() + " " + h.url() + " -> "
                    + h.statusCode().map(sc -> "HTTP " + sc).orElse("FAILED")
                    + " (" + h.durationMs() + "ms)"
                    + h.error().map(e -> " (" + e + ")").orElse("");
            case DiagnosticEvent.DiagnosticMessage m -> {
                String details = formatDetails(m.details());
                yield ts + " [" + cat + "] " + targetPrefix + m.message() + (details.isEmpty() ? "" : " " + details);
            }
        };
    }

    private static String formatCommandVerboseLine(
        String ts,
        String cat,
        String targetPrefix,
        DiagnosticEvent.CommandExecuted c,
        ShellDialect dialect
    ) {
        StringBuilder outcome = new StringBuilder();
        c.pid().ifPresent(p -> outcome.append(" pid=").append(p));
        c.exitCode().ifPresent(ec -> outcome.append(" exit=").append(ec));
        if (c.durationMs() > 0 || c.exitCode().isPresent()) {
            outcome.append(" (").append(c.durationMs()).append("ms)");
        }
        c.error().ifPresent(e -> outcome.append(" error=").append(e));

        if (c.kind() == CommandKind.PROBE) {
            return ts + " [" + cat + "] " + targetPrefix + "[probe] " + String.join(" ", c.argv()) + outcome;
        }

        StringBuilder sb = new StringBuilder();
        sb.append(ts).append(" [").append(cat).append("] ").append(targetPrefix)
            .append("[cmd] ").append(formatCommand(c, dialect)).append(outcome);
        if (c.stdoutLog().isPresent() || c.stderrLog().isPresent()) {
            sb.append(" [logs:");
            c.stdoutLog().ifPresent(p -> sb.append(" stdout=").append(p));
            c.stderrLog().ifPresent(p -> sb.append(" stderr=").append(p));
            sb.append("]");
        }
        return sb.toString();
    }

    private static String formatPowerShell(DiagnosticEvent.CommandExecuted cmd) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> entry : cmd.envDisplay().entrySet()) {
            parts.add("$env:" + entry.getKey() + "=" + quotePowerShell(entry.getValue()));
        }
        StringBuilder invoke = new StringBuilder();
        if (!cmd.argv().isEmpty()) {
            invoke.append("& ").append(quotePowerShell(cmd.argv().get(0)));
            for (int i = 1; i < cmd.argv().size(); i++) {
                invoke.append(' ').append(quotePowerShell(cmd.argv().get(i)));
            }
        }
        if (!invoke.isEmpty()) {
            parts.add(invoke.toString());
        }
        String body = String.join("; ", parts);
        if (cmd.workingDir().isPresent()) {
            return "Push-Location " + quotePowerShell(cmd.workingDir().get())
                + "; try { " + body + " } finally { Pop-Location }";
        }
        return body;
    }

    private static String formatBash(DiagnosticEvent.CommandExecuted cmd) {
        List<String> tokens = new ArrayList<>();
        for (Map.Entry<String, String> entry : cmd.envDisplay().entrySet()) {
            tokens.add(entry.getKey() + "=" + quoteBash(entry.getValue()));
        }
        for (String arg : cmd.argv()) {
            tokens.add(quoteBash(arg));
        }
        String exec = String.join(" ", tokens);
        if (cmd.workingDir().isPresent()) {
            return "(cd " + quoteBash(cmd.workingDir().get()) + " && " + exec + ")";
        }
        return exec;
    }

    private static String formatRaw(DiagnosticEvent.CommandExecuted cmd) {
        StringBuilder sb = new StringBuilder();
        cmd.workingDir().ifPresent(wd -> sb.append("cwd: ").append(wd).append('\n'));
        if (!cmd.envDisplay().isEmpty()) {
            sb.append("env:");
            for (Map.Entry<String, String> entry : cmd.envDisplay().entrySet()) {
                sb.append(' ').append(entry.getKey()).append('=').append(entry.getValue());
            }
            sb.append('\n');
        }
        sb.append("argv: ").append(cmd.argv());
        return sb.toString();
    }

    public static String quotePowerShell(String value) {
        Objects.requireNonNull(value, "value must not be null");
        return "'" + value.replace("'", "''") + "'";
    }

    public static String quoteBash(String value) {
        Objects.requireNonNull(value, "value must not be null");
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static String formatDetails(Map<String, String> details) {
        if (details.isEmpty()) {
            return "";
        }
        List<String> pairs = new ArrayList<>(details.size());
        for (Map.Entry<String, String> entry : details.entrySet()) {
            pairs.add(entry.getKey() + "=" + entry.getValue());
        }
        return "(" + String.join(", ", pairs) + ")";
    }
}
