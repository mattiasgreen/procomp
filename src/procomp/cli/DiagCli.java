package procomp.cli;

import procomp.core.common.DomainError;
import procomp.core.common.Json;
import procomp.core.common.JsonValue;
import procomp.core.common.Result;
import procomp.core.diagnostics.DiagnosticAnonymizer;
import procomp.core.diagnostics.DiagnosticCategory;
import procomp.core.diagnostics.DiagnosticCodec;
import procomp.core.diagnostics.DiagnosticEvent;
import procomp.core.diagnostics.ShellCommandFormatter;
import procomp.core.diagnostics.ShellDialect;
import procomp.core.project.Project;
import procomp.platform.HostEnvironment;
import procomp.shell.DiagnosticShell;
import procomp.shell.DiagnosticShell.ExportRequest;
import procomp.shell.StatusShell;
import procomp.shell.ports.Clock;
import procomp.shell.ports.DiagnosticStore.DiagnosticQuery;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * CLI parser and renderer for {@code procomp diag <logs|commands|export>}.
 */
public final class DiagCli {

    private static final String USAGE =
        "Usage: procomp diag <logs [-n <n>] [--since <dur|iso>] [--category <cat>] [--target <name>] [--json]"
            + " | commands [--all-probes] [--target <name>] [--shell ps|bash|raw] [-n <n>] [--json]"
            + " | export [-o <file>] [--format md|jsonl] [--raw] [--no-snapshot] [--since <dur|iso>] [--limit <n>] [--all] [--map-out <file>]>";

    private DiagCli() {}

    public sealed interface Action permits Action.Logs, Action.Commands, Action.Export {
        record Logs(
            int limit,
            Optional<String> sinceRaw,
            Optional<DiagnosticCategory> category,
            Optional<String> target,
            boolean follow,
            boolean json
        ) implements Action {}

        record Commands(
            boolean includeProbes,
            Optional<String> target,
            Optional<ShellDialect> shellOverride,
            int limit,
            boolean json
        ) implements Action {}

        record Export(
            Optional<Path> outputFile,
            DiagnosticAnonymizer.ExportFormat format,
            boolean anonymize,
            boolean includeSnapshot,
            Optional<String> sinceRaw,
            int limit,
            boolean all,
            Optional<Path> mapOutFile
        ) implements Action {}
    }

    public static Result<Action, String> parse(List<String> args) {
        if (args.isEmpty()) {
            return Result.err("Expected subcommand 'logs', 'commands', or 'export' after 'diag'. " + USAGE);
        }
        String sub = args.get(0);
        List<String> rest = args.subList(1, args.size());
        return switch (sub) {
            case "logs" -> parseLogs(rest);
            case "commands" -> parseCommands(rest);
            case "export" -> parseExport(rest);
            default -> Result.err("Unknown diag subcommand '" + sub + "'. " + USAGE);
        };
    }

    private static Result<Action, String> parseLogs(List<String> args) {
        int limit = DiagnosticQuery.DEFAULT_LIMIT;
        Optional<String> sinceRaw = Optional.empty();
        Optional<DiagnosticCategory> category = Optional.empty();
        Optional<String> target = Optional.empty();
        boolean follow = false;
        boolean json = false;

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            switch (arg) {
                case "--json" -> json = true;
                case "-f", "--follow" -> follow = true;
                case "-n", "--lines", "--limit" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '" + arg + "' requires a non-negative integer.");
                    }
                    Result<Integer, String> parsed = parseNonNegativeInt(args.get(++i));
                    if (parsed.isErr()) return parsed.castError();
                    limit = ((Result.Ok<Integer, String>) parsed).value();
                }
                case "--since" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '--since' requires a duration (e.g. 24h) or ISO-8601 timestamp.");
                    }
                    sinceRaw = Optional.of(args.get(++i));
                }
                case "--category" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '--category' requires a category name.");
                    }
                    String raw = args.get(++i);
                    Optional<DiagnosticCategory> cat = DiagnosticCategory.fromLabel(raw);
                    if (cat.isEmpty()) {
                        return Result.err("Unknown diagnostic category '" + raw + "'.");
                    }
                    category = cat;
                }
                case "--target" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '--target' requires a target name.");
                    }
                    target = Optional.of(args.get(++i));
                }
                default -> {
                    return Result.err("Unknown option '" + arg + "' for 'diag logs'. " + USAGE);
                }
            }
        }
        return Result.ok(new Action.Logs(limit, sinceRaw, category, target, follow, json));
    }

    private static Result<Action, String> parseCommands(List<String> args) {
        boolean includeProbes = false;
        Optional<String> target = Optional.empty();
        Optional<ShellDialect> shellOverride = Optional.empty();
        int limit = DiagnosticQuery.DEFAULT_LIMIT;
        boolean json = false;

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            switch (arg) {
                case "--all-probes" -> includeProbes = true;
                case "--json" -> json = true;
                case "-n", "--lines", "--limit" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '" + arg + "' requires a non-negative integer.");
                    }
                    Result<Integer, String> parsed = parseNonNegativeInt(args.get(++i));
                    if (parsed.isErr()) return parsed.castError();
                    limit = ((Result.Ok<Integer, String>) parsed).value();
                }
                case "--target" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '--target' requires a target name.");
                    }
                    target = Optional.of(args.get(++i));
                }
                case "--shell" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '--shell' requires ps, bash, or raw.");
                    }
                    String raw = args.get(++i);
                    Optional<ShellDialect> dialect = ShellDialect.fromCli(raw);
                    if (dialect.isEmpty()) {
                        return Result.err("Unknown shell dialect '" + raw + "'. Expected ps, bash, or raw.");
                    }
                    shellOverride = dialect;
                }
                default -> {
                    return Result.err("Unknown option '" + arg + "' for 'diag commands'. " + USAGE);
                }
            }
        }
        return Result.ok(new Action.Commands(includeProbes, target, shellOverride, limit, json));
    }

    private static Result<Action, String> parseExport(List<String> args) {
        Optional<Path> outputFile = Optional.empty();
        DiagnosticAnonymizer.ExportFormat format = DiagnosticAnonymizer.ExportFormat.MARKDOWN;
        boolean anonymize = true;
        boolean includeSnapshot = true;
        Optional<String> sinceRaw = Optional.empty();
        int limit = DiagnosticQuery.DEFAULT_EXPORT_LIMIT;
        boolean all = false;
        Optional<Path> mapOutFile = Optional.empty();

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            switch (arg) {
                case "-o", "--output" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '" + arg + "' requires a file path.");
                    }
                    outputFile = Optional.of(Path.of(args.get(++i)));
                }
                case "--format" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '--format' requires md or jsonl.");
                    }
                    String raw = args.get(++i);
                    Optional<DiagnosticAnonymizer.ExportFormat> fmt = DiagnosticAnonymizer.ExportFormat.fromCli(raw);
                    if (fmt.isEmpty()) {
                        return Result.err("Unknown export format '" + raw + "'. Expected md or jsonl.");
                    }
                    format = fmt.get();
                }
                case "--raw" -> anonymize = false;
                case "--anonymize" -> anonymize = true;
                case "--no-snapshot" -> includeSnapshot = false;
                case "--all" -> all = true;
                case "--since" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '--since' requires a duration (e.g. 24h) or ISO-8601 timestamp.");
                    }
                    sinceRaw = Optional.of(args.get(++i));
                }
                case "--limit", "-n" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '" + arg + "' requires a non-negative integer.");
                    }
                    Result<Integer, String> parsed = parseNonNegativeInt(args.get(++i));
                    if (parsed.isErr()) return parsed.castError();
                    limit = ((Result.Ok<Integer, String>) parsed).value();
                }
                case "--map-out" -> {
                    if (i + 1 >= args.size()) {
                        return Result.err("Option '--map-out' requires a file path.");
                    }
                    mapOutFile = Optional.of(Path.of(args.get(++i)));
                }
                default -> {
                    return Result.err("Unknown option '" + arg + "' for 'diag export'. " + USAGE);
                }
            }
        }
        return Result.ok(new Action.Export(outputFile, format, anonymize, includeSnapshot, sinceRaw, limit, all, mapOutFile));
    }

    static int execute(Action action, Project project, CliRuntime runtime) {
        Instant now = runtime.runtime().clock().map(Clock::now).orElseGet(Instant::now);
        return switch (action) {
            case Action.Logs logs -> executeLogs(logs, project, runtime, now);
            case Action.Commands cmds -> executeCommands(cmds, project, runtime);
            case Action.Export exp -> executeExport(exp, project, runtime, now);
        };
    }

    private static int executeLogs(Action.Logs req, Project project, CliRuntime runtime, Instant now) {
        Result<Optional<Instant>, String> sinceRes = parseSince(req.sinceRaw(), now);
        if (sinceRes instanceof Result.Err<Optional<Instant>, String>(String msg)) {
            runtime.err().println("Error: " + msg);
            return 2;
        }
        Optional<Instant> since = ((Result.Ok<Optional<Instant>, String>) sinceRes).value();
        DiagnosticQuery query = new DiagnosticQuery(since, req.category(), req.target(), false, true, req.limit(), false);
        return runtime.handleResult(
            runtime.diagnosticShell().flatMap(shell -> shell.query(project, query)),
            events -> {
                if (req.json() && !req.follow()) {
                    List<JsonValue> arr = new ArrayList<>(events.size());
                    for (DiagnosticEvent ev : events) {
                        arr.add(DiagnosticCodec.toJsonObject(ev));
                    }
                    runtime.out().println(Json.stringify(Json.arr(arr)));
                    return;
                }
                Instant lastTs = since.orElse(Instant.EPOCH);
                int printedCount = 0;
                for (DiagnosticEvent ev : events) {
                    printDiagLogEvent(ev, req.json(), runtime);
                    lastTs = ev.ts();
                    printedCount++;
                }
                runtime.out().flush();
                if (!req.follow()) {
                    return;
                }
                Optional<Clock> clockOpt = runtime.runtime().clock();
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        if (clockOpt.isPresent()) {
                            clockOpt.get().sleep(Duration.ofMillis(500));
                        } else {
                            Thread.sleep(500L);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    DiagnosticQuery pollQuery = new DiagnosticQuery(
                        Optional.of(lastTs), req.category(), req.target(), false, true, 0, true
                    );
                    Result<List<DiagnosticEvent>, DomainError> nextRes =
                        runtime.diagnosticShell().flatMap(shell -> shell.query(project, pollQuery));
                    if (nextRes instanceof Result.Ok<List<DiagnosticEvent>, DomainError>(List<DiagnosticEvent> nextEvents)) {
                        int skipped = 0;
                        for (DiagnosticEvent ev : nextEvents) {
                            if (ev.ts().equals(lastTs) && skipped < printedCount) {
                                skipped++;
                                continue;
                            }
                            printDiagLogEvent(ev, req.json(), runtime);
                            if (ev.ts().equals(lastTs)) {
                                printedCount++;
                            } else {
                                lastTs = ev.ts();
                                printedCount = 1;
                            }
                        }
                        runtime.out().flush();
                    }
                }
            }
        );
    }

    private static void printDiagLogEvent(DiagnosticEvent ev, boolean json, CliRuntime runtime) {
        if (json) {
            runtime.out().println(DiagnosticCodec.toJsonLine(ev));
        } else {
            runtime.out().println(ShellCommandFormatter.formatEventLine(
                ev, runtime.displayZone(), runtime.defaultShellDialect()
            ));
        }
    }

    private static int executeCommands(Action.Commands req, Project project, CliRuntime runtime) {
        ShellDialect dialect = req.shellOverride().orElse(runtime.defaultShellDialect());
        DiagnosticQuery query = new DiagnosticQuery(
            Optional.empty(), Optional.empty(), req.target(), true, req.includeProbes(), req.limit(), false
        );
        return runtime.handleResult(
            runtime.diagnosticShell().flatMap(shell -> shell.query(project, query)),
            events -> {
                if (req.json()) {
                    List<JsonValue> arr = new ArrayList<>(events.size());
                    for (DiagnosticEvent ev : events) {
                        arr.add(procomp.shell.DomainJson.diagnosticEventForApi(ev));
                    }
                    runtime.out().println(Json.stringify(Json.arr(arr)));
                } else {
                    for (DiagnosticEvent ev : events) {
                        if (ev instanceof DiagnosticEvent.CommandExecuted cmd) {
                            String ts = ShellCommandFormatter.formatLocalTimestamp(cmd.ts(), runtime.displayZone());
                            String tgt = cmd.target().map(t -> " [" + t + "]").orElse("");
                            String outcome = cmd.pid().map(p -> " pid=" + p).orElse("")
                                + cmd.exitCode().map(ec -> " exit=" + ec).orElse("")
                                + " (" + cmd.durationMs() + "ms)";
                            runtime.out().println(ts + " [" + cmd.kind().label() + "]" + tgt + outcome);
                            runtime.out().println("  " + ShellCommandFormatter.formatCommand(cmd, dialect));
                        }
                    }
                }
            }
        );
    }

    private static int executeExport(Action.Export req, Project project, CliRuntime runtime, Instant now) {
        Result<Optional<Instant>, String> sinceRes = parseSince(req.sinceRaw(), now);
        if (sinceRes instanceof Result.Err<Optional<Instant>, String>(String msg)) {
            runtime.err().println("Error: " + msg);
            return 2;
        }
        Optional<Instant> since = ((Result.Ok<Optional<Instant>, String>) sinceRes).value();

        Optional<DiagnosticAnonymizer.ProjectSnapshot> snapshot = Optional.empty();
        if (req.includeSnapshot()) {
            Result<StatusShell.EstateStatus, DomainError> statusRes =
                runtime.statusShell().flatMap(shell -> shell.status(project));
            if (statusRes instanceof Result.Ok<StatusShell.EstateStatus, DomainError>(StatusShell.EstateStatus estate)) {
                snapshot = Optional.of(DiagnosticShell.snapshotFromStatus(estate));
            }
        }

        Path projectStateDir = runtime.runtime().stateStore()
            .map(ss -> ss.projectStateDir(project.name()))
            .orElse(Path.of("."));
        DiagnosticAnonymizer.HostMetadata host = HostEnvironment.hostMetadata(projectStateDir);
        ExportRequest exportReq = new ExportRequest(
            host, req.format(), req.anonymize(), req.includeSnapshot(), since, req.limit(), req.all()
        );
        Optional<DiagnosticAnonymizer.ProjectSnapshot> finalSnapshot = snapshot;

        Result<DiagnosticAnonymizer.ExportBundle, DomainError> res =
            runtime.diagnosticShell().flatMap(shell -> shell.export(project, exportReq, finalSnapshot));
        if (res instanceof Result.Err<DiagnosticAnonymizer.ExportBundle, DomainError>(DomainError err)) {
            runtime.err().println("Error: " + err.format());
            return 1;
        }
        DiagnosticAnonymizer.ExportBundle bundle = ((Result.Ok<DiagnosticAnonymizer.ExportBundle, DomainError>) res).value();

        if (req.outputFile().isPresent()) {
            Path outPath = req.outputFile().get();
            try {
                Path parent = outPath.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(outPath, bundle.content(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                runtime.err().println("Error: Failed writing export file '" + outPath + "': " + e.getMessage());
                return 1;
            }
        } else {
            runtime.out().print(bundle.content());
            runtime.out().flush();
        }

        if (req.mapOutFile().isPresent()) {
            Path mapPath = req.mapOutFile().get();
            try {
                Path parent = mapPath.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Map<String, JsonValue> mapObj = new LinkedHashMap<>();
                for (Map.Entry<String, String> entry : bundle.reverseMap().entrySet()) {
                    mapObj.put(entry.getKey(), Json.str(entry.getValue()));
                }
                Files.writeString(mapPath, Json.stringify(Json.obj(mapObj)) + "\n", StandardCharsets.UTF_8);
            } catch (IOException e) {
                runtime.err().println("Error: Failed writing reverse map file '" + mapPath + "': " + e.getMessage());
                return 1;
            }
        }

        if (req.anonymize()) {
            runtime.err().println(bundle.summary().formatLine());
            req.outputFile().ifPresent(p -> runtime.err().println("Wrote anonymized export to " + p));
            req.mapOutFile().ifPresent(p -> runtime.err().println("Wrote local-only reverse map to " + p));
        }
        return 0;
    }

    static Result<Optional<Instant>, String> parseSince(Optional<String> rawOpt, Instant now) {
        if (rawOpt.isEmpty()) {
            return Result.ok(Optional.empty());
        }
        String raw = rawOpt.get().trim();
        if (raw.isEmpty()) {
            return Result.err("Option '--since' cannot be empty.");
        }
        char unit = raw.charAt(raw.length() - 1);
        if (raw.length() >= 2 && (unit == 's' || unit == 'm' || unit == 'h' || unit == 'd')) {
            String numPart = raw.substring(0, raw.length() - 1);
            try {
                long amount = Long.parseLong(numPart);
                if (amount < 0) {
                    return Result.err("Invalid --since duration '" + raw + "': must be non-negative.");
                }
                Duration dur = switch (unit) {
                    case 's' -> Duration.ofSeconds(amount);
                    case 'm' -> Duration.ofMinutes(amount);
                    case 'h' -> Duration.ofHours(amount);
                    case 'd' -> Duration.ofDays(amount);
                    default -> Duration.ZERO;
                };
                return Result.ok(Optional.of(now.minus(dur)));
            } catch (NumberFormatException ignored) {
                // Fall through to ISO-8601 parse
            }
        }
        try {
            return Result.ok(Optional.of(Instant.parse(raw)));
        } catch (DateTimeParseException e) {
            return Result.err("Invalid --since value '" + raw + "'. Use a duration like 30m, 24h, 7d or an ISO-8601 instant.");
        }
    }

    private static Result<Integer, String> parseNonNegativeInt(String raw) {
        try {
            int val = Integer.parseInt(raw.trim());
            if (val < 0) {
                return Result.err("Expected non-negative integer, got '" + raw + "'.");
            }
            return Result.ok(val);
        } catch (NumberFormatException e) {
            return Result.err("Expected non-negative integer, got '" + raw + "'.");
        }
    }
}
