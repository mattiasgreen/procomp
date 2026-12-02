package procomp.cli;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.diagnostics.DiagnosticCategory;
import procomp.core.diagnostics.DiagnosticEvent;
import procomp.core.project.Project;
import procomp.platform.HostEnvironment;
import procomp.platform.SystemClock;
import procomp.shell.DiagnosticSession;
import procomp.shell.LogsShell.LogsRequest;
import procomp.shell.ProjectLoader.LoadedProject;
import procomp.shell.ports.Clock;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * JEP 458 CLI entry point for procomp.
 */
public final class Procomp {

    private Procomp() {}

    private sealed interface CliCommand permits
        CliCommand.Routing, CliCommand.ProcessCommand, CliCommand.Build, CliCommand.Git, CliCommand.Gateway, CliCommand.Status, CliCommand.Logs, CliCommand.Diag, CliCommand.Ui {
        record Routing(RoutingCli.Action action) implements CliCommand {}
        record ProcessCommand(ProcessCli.Action action) implements CliCommand {}
        record Build(BuildCli.Action action) implements CliCommand {}
        record Git(GitCli.Action action) implements CliCommand {}
        record Gateway(GatewayCli.Action action) implements CliCommand {}
        record Status(StatusCli.Action action) implements CliCommand {}
        record Logs(LogsRequest request) implements CliCommand {}
        record Diag(DiagCli.Action action) implements CliCommand {}
        record Ui(UiCli.Options options) implements CliCommand {}
    }

    public static void main(String[] args) {
        PrintWriter out = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
        PrintWriter err = new PrintWriter(System.err, true, StandardCharsets.UTF_8);
        int exitCode = run(args, CliRuntime.system(out, err));
        out.flush();
        err.flush();
        System.exit(exitCode);
    }

    public static int run(String[] args, CliRuntime runtime) {
        Objects.requireNonNull(args, "args");
        Objects.requireNonNull(runtime, "runtime");
        Result<ParsedArgs, String> parsedRes = parseArgs(args);
        if (parsedRes instanceof Result.Err<ParsedArgs, String>(String msg)) {
            runtime.err().println("Error: " + msg);
            return 2;
        }
        ParsedArgs parsed = ((Result.Ok<ParsedArgs, String>) parsedRes).value();

        if (parsed.help()) {
            printUsage(runtime.out());
            return 0;
        }
        if (parsed.version()) {
            runtime.out().println("procomp " + ProcompVersion.resolve());
            return 0;
        }
        if (parsed.commandArgs().isEmpty()) {
            printUsage(runtime.out());
            return 0;
        }

        String command = parsed.commandArgs().get(0);
        List<String> subArgs = parsed.commandArgs().subList(1, parsed.commandArgs().size());
        Result<CliCommand, String> commandRes = parseCommand(command, subArgs);
        if (commandRes instanceof Result.Err<CliCommand, String>(String msg)) {
            runtime.err().println("Error: " + msg);
            return 2;
        }
        CliCommand cliCommand = ((Result.Ok<CliCommand, String>) commandRes).value();

        CliRuntime verboseRuntime = parsed.verbose() ? runtime.withVerbose() : runtime;

        if (cliCommand instanceof CliCommand.Ui(UiCli.Options options)) {
            return UiCli.execute(options, parsed.configOverride(), verboseRuntime);
        }

        boolean recordSession = !(cliCommand instanceof CliCommand.Diag);
        Clock sessionClock = verboseRuntime.runtime().clock().orElseGet(SystemClock::new);
        String runId = DiagnosticSession.newRunId();
        String invocation = "procomp " + String.join(" ", args);
        Instant sessionStartedAt = sessionClock.now();
        DiagnosticSession session = new DiagnosticSession(
            runId,
            verboseRuntime.runtime().diagnosticStore(),
            sessionClock,
            verboseRuntime.runtime().observer()
        );
        CliRuntime effectiveRuntime = recordSession
            ? verboseRuntime.withDiagnosticSession(session)
            : verboseRuntime;

        if (recordSession) {
            session.emit(new DiagnosticEvent.SessionStarted(
                sessionStartedAt,
                runId,
                DiagnosticCategory.SESSION,
                Optional.empty(),
                "cli",
                invocation,
                HostEnvironment.osName(),
                HostEnvironment.osArch(),
                HostEnvironment.javaVersion()
            ));
        }

        Result<LoadedProject, DomainError> projRes = effectiveRuntime.projectLoader()
            .flatMap(loader -> loader.loadWithPath(parsed.configOverride()));
        if (projRes instanceof Result.Err<LoadedProject, DomainError>(DomainError error)) {
            effectiveRuntime.err().println("Error: " + error.format());
            if (recordSession) {
                Instant finishedAt = sessionClock.now();
                session.emit(new DiagnosticEvent.SessionFinished(
                    finishedAt,
                    runId,
                    DiagnosticCategory.SESSION,
                    Optional.empty(),
                    "cli",
                    invocation,
                    1,
                    Math.max(0L, Duration.between(sessionStartedAt, finishedAt).toMillis()),
                    Optional.of(error.format())
                ));
            }
            return 1;
        }
        LoadedProject loaded = ((Result.Ok<LoadedProject, DomainError>) projRes).value();
        if (recordSession) {
            session.bindProject(loaded.project().name());
        }

        int exitCode = executeCommand(cliCommand, loaded, effectiveRuntime);
        if (recordSession) {
            Instant finishedAt = sessionClock.now();
            session.emit(new DiagnosticEvent.SessionFinished(
                finishedAt,
                runId,
                DiagnosticCategory.SESSION,
                Optional.empty(),
                "cli",
                invocation,
                exitCode,
                Math.max(0L, Duration.between(sessionStartedAt, finishedAt).toMillis()),
                Optional.empty()
            ));
        }
        return exitCode;
    }

    private static Result<CliCommand, String> parseCommand(String command, List<String> subArgs) {
        return switch (command) {
            case "route", "profile" -> RoutingCli.parse(command, subArgs).map(CliCommand.Routing::new);
            case "start", "stop", "restart", "inspect", "gc" -> ProcessCli.parse(command, subArgs).map(CliCommand.ProcessCommand::new);
            case "build" -> BuildCli.parse(subArgs).map(CliCommand.Build::new);
            case "git" -> GitCli.parse(subArgs).map(CliCommand.Git::new);
            case "gateway" -> GatewayCli.parse(subArgs).map(CliCommand.Gateway::new);
            case "status" -> StatusCli.parse(subArgs).map(CliCommand.Status::new);
            case "logs" -> LogsCli.parse(subArgs).map(CliCommand.Logs::new);
            case "diag" -> DiagCli.parse(subArgs).map(CliCommand.Diag::new);
            case "ui" -> UiCli.parse(subArgs).map(CliCommand.Ui::new);
            default -> Result.err("Unknown command '" + command + "'. Run 'procomp --help' for usage.");
        };
    }

    private static int executeCommand(CliCommand cliCommand, LoadedProject loaded, CliRuntime runtime) {
        Project project = loaded.project();
        return switch (cliCommand) {
            case CliCommand.Routing(RoutingCli.Action action) -> RoutingCli.execute(action, loaded, runtime);
            case CliCommand.ProcessCommand(ProcessCli.Action action) -> ProcessCli.execute(action, project, runtime);
            case CliCommand.Build(BuildCli.Action action) -> BuildCli.execute(action, project, runtime);
            case CliCommand.Git(GitCli.Action action) -> GitCli.execute(action, project, runtime);
            case CliCommand.Gateway(GatewayCli.Action action) -> GatewayCli.execute(action, project, runtime);
            case CliCommand.Status(StatusCli.Action action) -> StatusCli.execute(action, project, runtime);
            case CliCommand.Logs(LogsRequest request) -> LogsCli.execute(request, project, runtime);
            case CliCommand.Diag(DiagCli.Action action) -> DiagCli.execute(action, project, runtime);
            case CliCommand.Ui _ -> throw new IllegalStateException("Ui command must be dispatched via UiCli.execute");
        };
    }

    private static Result<ParsedArgs, String> parseArgs(String[] args) {
        boolean help = false;
        boolean version = false;
        boolean verbose = false;
        Optional<Path> configOverride = Optional.empty();
        List<String> commandArgs = new ArrayList<>();
        boolean seenCommand = false;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--help".equals(arg) || "-h".equals(arg)) {
                help = true;
                continue;
            }
            if (!seenCommand && ("--version".equals(arg) || "-V".equals(arg))) {
                version = true;
                continue;
            }
            if ("--verbose".equals(arg) || "-v".equals(arg)) {
                verbose = true;
                continue;
            }
            if ("--config".equals(arg)) {
                if (i + 1 >= args.length || args[i + 1].isBlank()) {
                    return Result.err("Option '--config' requires a file path.");
                }
                String rawPath = args[++i];
                try {
                    configOverride = Optional.of(Path.of(rawPath));
                } catch (java.nio.file.InvalidPathException e) {
                    return Result.err("Invalid --config path '" + rawPath + "': " + e.getMessage());
                }
                continue;
            }
            if (arg.startsWith("--config=")) {
                String pathVal = arg.substring("--config=".length());
                if (pathVal.isBlank()) {
                    return Result.err("Option '--config=' requires a non-empty file path.");
                }
                try {
                    configOverride = Optional.of(Path.of(pathVal));
                } catch (java.nio.file.InvalidPathException e) {
                    return Result.err("Invalid --config path '" + pathVal + "': " + e.getMessage());
                }
                continue;
            }
            if (!seenCommand && arg.startsWith("-")) {
                return Result.err("Unknown option '" + arg + "'. Run 'procomp --help' for usage.");
            }
            seenCommand = true;
            commandArgs.add(arg);
        }

        return Result.ok(new ParsedArgs(help, version, verbose, configOverride, commandArgs));
    }

    private static void printUsage(PrintWriter out) {
        out.println("""
            Usage: procomp [--config <path>] [-v|--verbose] <command> [args...]

            Global options:
              -h, --help          Show this help message
              -V, --version       Show installed procomp version
              -v, --verbose       Emit ISO-8601 diagnostics and shell-translated commands to stderr (masks secrets)
                  --config <path> Use explicit procomp.json path (overrides PROCOMP_CONFIG and walk-up)

            Commands:
              build [service...]                  Build Service(s) with their Builder (--force, --cancel, --timeout <sec>, --json)
              git <status|branches|clone|fetch|pull|switch|stash|cancel|logs>
                                                  Manage Repository checkouts (non-authoring; tracked Git Runs)
              start [service...]                  Start local Service Process(es) (-d|--detach, --timeout <sec>)
              stop [service...]                   Stop Managed Service Process(es) (--all, --kill-conflict)
              restart [service...]                Restart Managed Service Process(es) (-d|--detach, --timeout <sec>)
              gc [service...] [--json]            Run JVM garbage collection (jcmd GC.run) on running LOCAL/selected JVM(s)
              status [--json]                     Show estate Routing Table, Process ownership, Health, Build, Git, and Gateway
              inspect <service>                   Deep read-only Inspection of a Service's Process, Build Run & Repository (--json)
              logs <service>                      Read raw stdout/stderr logs (-n|--lines <n>, -f|--follow, --err, --path, --build|--git)
              diag <logs|commands|export>         Inspect persisted Diagnostic Log, OS Command Records, or export anonymized bundle
              route [service... <local|remote>]   Show or update the Project's Routing Table (--json)
              profile <list|use|save|delete>      List, apply, save, or delete named routing Profiles (--json on list)
              gateway <start|stop|restart|status|reconcile|logs>
                                                  Manage the local Gateway (-d|--detach, --timeout <sec>, --json, logs)
              git hooks <status|install|upgrade> [repository...]
                                                  Check or install/upgrade mandatory Git hooks across Repositories (--json)
              ui [--port <n>] [--open]            Start the localhost Web UI (default 127.0.0.1:9090)""");
    }

    private record ParsedArgs(
        boolean help,
        boolean version,
        boolean verbose,
        Optional<Path> configOverride,
        List<String> commandArgs
    ) {}
}
