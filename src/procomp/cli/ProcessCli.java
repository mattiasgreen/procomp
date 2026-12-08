package procomp.cli;

import procomp.core.build.BuildRunRecord;
import procomp.core.build.ObservedBuildRun;
import procomp.core.common.Json;
import procomp.core.common.Result;
import procomp.core.process.DiagnosticCommand;
import procomp.core.process.GcTargetResult;
import procomp.core.process.InspectionReport;
import procomp.core.process.ParentProcess;
import procomp.core.project.Project;
import procomp.core.routing.Route;
import procomp.shell.DomainJson;
import procomp.shell.ProcessShell.GcRequest;
import procomp.shell.ProcessShell.GcResult;
import procomp.shell.ProcessShell.RestartRequest;
import procomp.shell.ProcessShell.RestartResult;
import procomp.shell.ProcessShell.RestartServiceOutcome;
import procomp.shell.ProcessShell.StartDisposition;
import procomp.shell.ProcessShell.StartRequest;
import procomp.shell.ProcessShell.StartResult;
import procomp.shell.ProcessShell.StartServiceOutcome;
import procomp.shell.ProcessShell.StopRequest;
import procomp.shell.ProcessShell.StopResult;
import procomp.shell.ProcessShell.StopServiceOutcome;

import java.io.PrintWriter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * CLI argument parser and output renderer for {@code procomp inspect}, {@code start}, and {@code stop}.
 */
public final class ProcessCli {

    public sealed interface Action permits Action.Inspect, Action.Start, Action.Stop, Action.Restart, Action.Gc {
        record Inspect(String serviceName, boolean json) implements Action {}

        record Gc(List<String> services, boolean json) implements Action {}

        record Start(
            List<String> services,
            boolean all,
            java.util.Optional<String> profile,
            boolean detach,
            Duration timeout,
            int jobs
        ) implements Action {}

        record Stop(
            List<String> services,
            boolean all,
            java.util.Optional<String> profile,
            boolean killConflict,
            int jobs
        ) implements Action {}

        record Restart(
            List<String> services,
            boolean all,
            java.util.Optional<String> profile,
            boolean detach,
            Duration timeout,
            int jobs
        ) implements Action {}
    }

    private ProcessCli() {}

    public static Result<Action, String> parse(String command, List<String> args) {
        return switch (command) {
            case "inspect" -> parseInspect(args);
            case "start" -> parseStart(args);
            case "stop" -> parseStop(args);
            case "restart" -> parseRestart(args);
            case "gc" -> parseGc(args);
            default -> Result.err("Unknown process command '" + command + "'.");
        };
    }

    private static Result<Action, String> parseGc(List<String> args) {
        boolean json = false;
        List<String> services = new ArrayList<>();
        for (String arg : args) {
            if ("--json".equals(arg)) {
                json = true;
            } else if (arg.startsWith("-")) {
                return Result.err("Unknown option '" + arg + "' for 'gc'. Usage: procomp gc [service...] [--json]");
            } else {
                if (arg.isBlank()) {
                    return Result.err("Service name must not be blank.");
                }
                services.add(arg);
            }
        }
        return Result.ok(new Action.Gc(services, json));
    }

    private static Result<Action, String> parseStop(List<String> args) {
        boolean all = false;
        boolean killConflict = false;
        java.util.Optional<String> profile = java.util.Optional.empty();
        int jobs = StopRequest.DEFAULT_JOBS;
        List<String> services = new ArrayList<>();

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("--all".equals(arg)) {
                all = true;
            } else if ("--kill-conflict".equals(arg)) {
                killConflict = true;
            } else if (CliFormat.isProfileOption(arg)) {
                Result<CliFormat.ParsedOption<String>, String> pRes = CliFormat.parseProfileOption(args, i);
                if (pRes instanceof Result.Err<CliFormat.ParsedOption<String>, String>(String msg)) {
                    return Result.err(msg);
                }
                var opt = ((Result.Ok<CliFormat.ParsedOption<String>, String>) pRes).value();
                profile = java.util.Optional.of(opt.value());
                i = opt.nextIndex();
            } else if (CliFormat.isJobsOption(arg)) {
                Result<CliFormat.ParsedOption<Integer>, String> jRes = CliFormat.parseJobsOption(args, i);
                if (jRes instanceof Result.Err<CliFormat.ParsedOption<Integer>, String>(String msg)) {
                    return Result.err(msg);
                }
                var opt = ((Result.Ok<CliFormat.ParsedOption<Integer>, String>) jRes).value();
                jobs = opt.value();
                i = opt.nextIndex();
            } else if (arg.startsWith("-")) {
                return Result.err(
                    "Unknown option '" + arg + "' for 'stop'. Usage: procomp stop [service...] [--all] [--profile <name>] [--kill-conflict] [-j|--jobs <n>]"
                );
            } else {
                if (arg.isBlank()) {
                    return Result.err("Service name must not be blank.");
                }
                services.add(arg);
            }
        }
        if (killConflict && services.isEmpty()) {
            return Result.err("Option '--kill-conflict' requires one or more explicit <service> arguments.");
        }
        if (profile.isPresent() && all) {
            return Result.err("Options '--profile' and '--all' are mutually exclusive for 'stop'.");
        }
        if (profile.isPresent() && !services.isEmpty()) {
            return Result.err("Option '--profile' cannot be combined with explicit <service> arguments for 'stop'.");
        }
        return Result.ok(new Action.Stop(services, all, profile, killConflict, jobs));
    }

    private static Result<Action, String> parseStart(List<String> args) {
        boolean all = false;
        java.util.Optional<String> profile = java.util.Optional.empty();
        boolean detach = false;
        Duration timeout = StartRequest.DEFAULT_TIMEOUT;
        int jobs = StartRequest.DEFAULT_JOBS;
        List<String> services = new ArrayList<>();

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("--all".equals(arg)) {
                all = true;
            } else if ("-d".equals(arg) || "--detach".equals(arg)) {
                detach = true;
            } else if (CliFormat.isProfileOption(arg)) {
                Result<CliFormat.ParsedOption<String>, String> pRes = CliFormat.parseProfileOption(args, i);
                if (pRes instanceof Result.Err<CliFormat.ParsedOption<String>, String>(String msg)) {
                    return Result.err(msg);
                }
                var opt = ((Result.Ok<CliFormat.ParsedOption<String>, String>) pRes).value();
                profile = java.util.Optional.of(opt.value());
                i = opt.nextIndex();
            } else if (CliFormat.isJobsOption(arg)) {
                Result<CliFormat.ParsedOption<Integer>, String> jRes = CliFormat.parseJobsOption(args, i);
                if (jRes instanceof Result.Err<CliFormat.ParsedOption<Integer>, String>(String msg)) {
                    return Result.err(msg);
                }
                var opt = ((Result.Ok<CliFormat.ParsedOption<Integer>, String>) jRes).value();
                jobs = opt.value();
                i = opt.nextIndex();
            } else if (CliFormat.isTimeoutOption(arg)) {
                Result<CliFormat.ParsedOption<Duration>, String> tRes = CliFormat.parseTimeoutOption(args, i);
                if (tRes instanceof Result.Err<CliFormat.ParsedOption<Duration>, String>(String msg)) {
                    return Result.err(msg);
                }
                var opt = ((Result.Ok<CliFormat.ParsedOption<Duration>, String>) tRes).value();
                timeout = opt.value();
                i = opt.nextIndex();
            } else if (arg.startsWith("-")) {
                return Result.err(
                    "Unknown option '" + arg + "' for 'start'. Usage: procomp start [service...] [--all] [--profile <name>] [-d|--detach] [-j|--jobs <n>] [--timeout <seconds>]"
                );
            } else {
                if (arg.isBlank()) {
                    return Result.err("Service name must not be blank.");
                }
                services.add(arg);
            }
        }
        if (all && profile.isPresent()) {
            return Result.err("Options '--all' and '--profile' are mutually exclusive for 'start'.");
        }
        if (profile.isPresent() && !services.isEmpty()) {
            return Result.err("Option '--profile' cannot be combined with explicit <service> arguments for 'start'.");
        }
        if (all && !services.isEmpty()) {
            return Result.err("Option '--all' cannot be combined with explicit <service> arguments for 'start'.");
        }
        return Result.ok(new Action.Start(services, all, profile, detach, timeout, jobs));
    }

    private static Result<Action, String> parseRestart(List<String> args) {
        boolean all = false;
        java.util.Optional<String> profile = java.util.Optional.empty();
        boolean detach = false;
        Duration timeout = RestartRequest.DEFAULT_TIMEOUT;
        int jobs = RestartRequest.DEFAULT_JOBS;
        List<String> services = new ArrayList<>();

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("--all".equals(arg)) {
                all = true;
            } else if ("-d".equals(arg) || "--detach".equals(arg)) {
                detach = true;
            } else if (CliFormat.isProfileOption(arg)) {
                Result<CliFormat.ParsedOption<String>, String> pRes = CliFormat.parseProfileOption(args, i);
                if (pRes instanceof Result.Err<CliFormat.ParsedOption<String>, String>(String msg)) {
                    return Result.err(msg);
                }
                var opt = ((Result.Ok<CliFormat.ParsedOption<String>, String>) pRes).value();
                profile = java.util.Optional.of(opt.value());
                i = opt.nextIndex();
            } else if (CliFormat.isJobsOption(arg)) {
                Result<CliFormat.ParsedOption<Integer>, String> jRes = CliFormat.parseJobsOption(args, i);
                if (jRes instanceof Result.Err<CliFormat.ParsedOption<Integer>, String>(String msg)) {
                    return Result.err(msg);
                }
                var opt = ((Result.Ok<CliFormat.ParsedOption<Integer>, String>) jRes).value();
                jobs = opt.value();
                i = opt.nextIndex();
            } else if (CliFormat.isTimeoutOption(arg)) {
                Result<CliFormat.ParsedOption<Duration>, String> tRes = CliFormat.parseTimeoutOption(args, i);
                if (tRes instanceof Result.Err<CliFormat.ParsedOption<Duration>, String>(String msg)) {
                    return Result.err(msg);
                }
                var opt = ((Result.Ok<CliFormat.ParsedOption<Duration>, String>) tRes).value();
                timeout = opt.value();
                i = opt.nextIndex();
            } else if (arg.startsWith("-")) {
                return Result.err(
                    "Unknown option '" + arg + "' for 'restart'. Usage: procomp restart [service...] [--all] [--profile <name>] [-d|--detach] [-j|--jobs <n>] [--timeout <seconds>]"
                );
            } else {
                if (arg.isBlank()) {
                    return Result.err("Service name must not be blank.");
                }
                services.add(arg);
            }
        }
        if (all && profile.isPresent()) {
            return Result.err("Options '--all' and '--profile' are mutually exclusive for 'restart'.");
        }
        if (profile.isPresent() && !services.isEmpty()) {
            return Result.err("Option '--profile' cannot be combined with explicit <service> arguments for 'restart'.");
        }
        return Result.ok(new Action.Restart(services, all, profile, detach, timeout, jobs));
    }

    private static Result<Action, String> parseInspect(List<String> args) {
        String serviceName = null;
        boolean json = false;
        for (String arg : args) {
            if ("--json".equals(arg)) {
                json = true;
            } else if (arg.startsWith("-")) {
                return Result.err("Unknown option '" + arg + "' for 'inspect'. Usage: procomp inspect <service> [--json]");
            } else if (serviceName == null) {
                if (arg.isBlank()) {
                    return Result.err("Service name must not be blank.");
                }
                serviceName = arg;
            } else {
                return Result.err("Unexpected extra argument '" + arg + "'. Usage: procomp inspect <service> [--json]");
            }
        }
        if (serviceName == null) {
            return Result.err("Missing required <service> argument. Usage: procomp inspect <service> [--json]");
        }
        return Result.ok(new Action.Inspect(serviceName, json));
    }

    static int execute(Action action, Project project, CliRuntime runtime) {
        return switch (action) {
            case Action.Start s -> {
                Result<StartResult, procomp.core.common.DomainError> res = runtime.processShell()
                    .flatMap(shell -> shell.start(
                        project,
                        new StartRequest(s.services(), s.all(), s.profile(), s.detach(), s.timeout(), s.jobs())
                    ));
                if (res instanceof Result.Err<StartResult, procomp.core.common.DomainError>(var err)) {
                    runtime.err().println("Error: " + err.format());
                    yield 1;
                }
                StartResult result = ((Result.Ok<StartResult, procomp.core.common.DomainError>) res).value();
                renderStartResult(result, runtime.out());
                yield result.hasFailures() ? 1 : 0;
            }
            case Action.Stop s -> {
                Result<StopResult, procomp.core.common.DomainError> res = runtime.processShell()
                    .flatMap(shell -> shell.stop(
                        project,
                        new StopRequest(s.services(), s.all(), s.profile(), s.killConflict(), StopRequest.DEFAULT_GRACEFUL_TIMEOUT, s.jobs())
                    ));
                if (res instanceof Result.Err<StopResult, procomp.core.common.DomainError>(var err)) {
                    runtime.err().println("Error: " + err.format());
                    yield 1;
                }
                StopResult result = ((Result.Ok<StopResult, procomp.core.common.DomainError>) res).value();
                renderStopResult(result, runtime.out());
                yield result.hasFailures() ? 1 : 0;
            }
            case Action.Restart r -> {
                Result<RestartResult, procomp.core.common.DomainError> res = runtime.processShell()
                    .flatMap(shell -> shell.restart(
                        project,
                        new RestartRequest(
                            r.services(), r.all(), r.profile(), r.detach(), r.timeout(), RestartRequest.DEFAULT_GRACEFUL_TIMEOUT, r.jobs()
                        )
                    ));
                if (res instanceof Result.Err<RestartResult, procomp.core.common.DomainError>(var err)) {
                    runtime.err().println("Error: " + err.format());
                    yield 1;
                }
                RestartResult result = ((Result.Ok<RestartResult, procomp.core.common.DomainError>) res).value();
                renderRestartResult(result, runtime.out());
                yield result.hasFailures() ? 1 : 0;
            }
            case Action.Inspect(String serviceName, boolean json) -> runtime.handleResult(
                runtime.processShell().flatMap(shell -> shell.inspect(project, serviceName)),
                report -> {
                    Result<ObservedBuildRun, procomp.core.common.DomainError> buildRes =
                        runtime.buildShell().flatMap(b -> b.inspectBuild(project, serviceName));
                    java.util.Optional<ObservedBuildRun> buildRun =
                        buildRes instanceof Result.Ok<ObservedBuildRun, procomp.core.common.DomainError>(ObservedBuildRun obs)
                            ? java.util.Optional.of(obs)
                            : java.util.Optional.empty();
                    java.util.Optional<procomp.shell.GitShell.RepositoryStatusRow> gitRow = java.util.Optional.empty();
                    var repoOpt = project.service(serviceName).flatMap(procomp.core.project.ServiceDefinition::repository);
                    if (repoOpt.isPresent()) {
                        var gitRes = runtime.gitShell().flatMap(g -> g.observeRepository(project, repoOpt.get()));
                        if (gitRes instanceof Result.Ok<procomp.shell.GitShell.RepositoryStatusRow, procomp.core.common.DomainError>(var gr)) {
                            gitRow = java.util.Optional.of(gr);
                        }
                    }
                    if (json) {
                        renderInspectJson(project, report, buildRun, gitRow, runtime.out());
                    } else {
                        renderInspectText(report, buildRun, gitRow, runtime.out());
                    }
                }
            );
            case Action.Gc(List<String> services, boolean json) -> {
                Result<GcResult, procomp.core.common.DomainError> res = runtime.processShell()
                    .flatMap(shell -> shell.gc(project, new GcRequest(services)));
                if (res instanceof Result.Err<GcResult, procomp.core.common.DomainError>(var err)) {
                    runtime.err().println("Error: " + err.format());
                    yield 1;
                }
                GcResult result = ((Result.Ok<GcResult, procomp.core.common.DomainError>) res).value();
                if (json) {
                    runtime.out().println(Json.stringify(DomainJson.gcResult(result)));
                } else {
                    renderGcResult(result, runtime.out());
                }
                yield result.failedCount() > 0 ? 1 : 0;
            }
        };
    }

    private static void renderGcResult(GcResult result, PrintWriter out) {
        if (result.results().isEmpty()) {
            out.println("No GC targets found.");
            return;
        }
        for (GcTargetResult item : result.results()) {
            String pidPart = item.pid().map(p -> " (PID " + p + ")").orElse("");
            String status = switch (item.disposition()) {
                case RAN -> "GC ran";
                case SKIPPED_NOT_RUNNING -> "skipped (not running)";
                case SKIPPED_NON_JVM -> "skipped (not a JVM process)";
                case FAILED -> "FAILED: " + item.detail().orElse("unknown error");
            };
            out.println("  " + item.target() + pidPart + ": " + status);
        }
        out.println("Summary: " + result.ranCount() + " ran, " + result.skippedCount() + " skipped, " + result.failedCount() + " failed.");
    }

    private static void renderStartResult(StartResult result, PrintWriter out) {
        if (!result.scopeDescription().isBlank()) {
            out.println("Scope: " + result.scopeDescription());
        }
        if (result.outcomes().isEmpty() && result.failures().isEmpty()) {
            out.println("No Services routed LOCAL in the Routing Table — nothing to start.");
            out.println("Use 'procomp route <service> local' or 'procomp profile use <name>' to select a LOCAL slice.");
            return;
        }
        int spawned = 0;
        int reused = 0;
        for (StartServiceOutcome item : result.outcomes()) {
            if (item.disposition() == StartDisposition.SPAWNED) {
                spawned++;
            } else {
                reused++;
            }
            String pidText = item.discovery().pid().map(p -> "PID " + p).orElse("PID -");
            String ownerText = item.discovery().ownership().name()
                + item.discovery().provenance().map(p -> " (" + p + ")").orElse("");
            String actionWord = item.disposition() == StartDisposition.SPAWNED ? "spawned" : "reused";
            String stateLabel = item.discovery().lifecycle().name()
                + item.discovery().health().map(h -> "/" + h.name()).orElse("");
            out.println(item.service() + ": " + actionWord + " " + ownerText + " [" + pidText + ", " + stateLabel + "]");
            if (item.desiredRoute() == Route.REMOTE) {
                out.println("  note: route remains REMOTE (run 'procomp route " + item.service() + " local' to route locally)");
            }
        }
        for (procomp.shell.ProcessShell.TargetFailure fail : result.failures()) {
            out.println(fail.service() + ": FAILED [" + fail.error().code() + "] " + fail.error().message());
        }
        out.println("Summary: " + spawned + " started, " + reused + " reused"
            + (result.failures().isEmpty() ? "" : ", " + result.failures().size() + " failed")
            + (result.detached() ? " (detached)." : "."));
    }

    private static void renderRestartResult(RestartResult result, PrintWriter out) {
        if (!result.scopeDescription().isBlank()) {
            out.println("Scope: " + result.scopeDescription());
        }
        if (result.outcomes().isEmpty() && result.failures().isEmpty()) {
            out.println("No running Managed Services — nothing to restart.");
            return;
        }
        int restarted = 0;
        int spawned = 0;
        int sparedUnmanaged = 0;
        for (RestartServiceOutcome item : result.outcomes()) {
            String pidText = item.discovery().pid().map(p -> "PID " + p).orElse("PID -");
            String ownerText = item.discovery().ownership().name()
                + item.discovery().provenance().map(p -> " (" + p + ")").orElse("");
            String stateLabel = item.discovery().lifecycle().name()
                + item.discovery().health().map(h -> "/" + h.name()).orElse("");
            switch (item.disposition()) {
                case RESTARTED -> {
                    restarted++;
                    out.println(item.service() + ": restarted " + ownerText + " [" + pidText + ", " + stateLabel + "]");
                }
                case SPAWNED -> {
                    spawned++;
                    out.println(item.service() + ": spawned " + ownerText + " [" + pidText + ", " + stateLabel + "]");
                }
                case SPARED_UNMANAGED -> {
                    sparedUnmanaged++;
                    out.println(item.service() + ": spared Unmanaged Process [" + pidText + "] (never killed by procomp)");
                }
            }
        }
        for (procomp.shell.ProcessShell.TargetFailure fail : result.failures()) {
            out.println(fail.service() + ": FAILED [" + fail.error().code() + "] " + fail.error().message());
        }
        StringBuilder summary = new StringBuilder();
        summary.append("Summary: ").append(restarted).append(" restarted");
        if (spawned > 0) {
            summary.append(", ").append(spawned).append(" started");
        }
        if (sparedUnmanaged > 0) {
            summary.append(", ").append(sparedUnmanaged).append(" Unmanaged spared");
        }
        if (!result.failures().isEmpty()) {
            summary.append(", ").append(result.failures().size()).append(" failed");
        }
        summary.append(result.detached() ? " (detached)." : ".");
        out.println(summary);
    }

    private static void renderStopResult(StopResult result, PrintWriter out) {
        if (!result.scopeDescription().isBlank()) {
            out.println("Scope: " + result.scopeDescription());
        }
        int stopped = 0;
        int sparedUnmanaged = 0;
        for (StopServiceOutcome item : result.outcomes()) {
            String pidText = item.pid().map(p -> " (PID " + p + ")").orElse("");
            switch (item.disposition()) {
                case STOPPED_MANAGED -> {
                    stopped++;
                    out.println(item.service() + ": stopped Managed Process" + pidText);
                }
                case CLEANED_CRASHED ->
                    out.println(item.service() + ": cleaned up crashed Managed record" + pidText);
                case SPARED_UNMANAGED -> {
                    sparedUnmanaged++;
                    out.println(item.service() + ": spared Unmanaged"
                        + item.provenance().map(p -> " (" + p + ")").orElse("") + " Process" + pidText);
                }
                case SPARED_CONFLICT ->
                    out.println(item.service() + ": spared Conflict Process" + pidText + " (pass --kill-conflict with explicit service to stop)");
                case KILLED_CONFLICT -> {
                    stopped++;
                    out.println(item.service() + ": killed Conflict Process" + pidText + " with explicit consent");
                }
                case ALREADY_STOPPED -> { /* omit noise for already stopped services unless needed */ }
            }
        }
        for (procomp.shell.ProcessShell.TargetFailure fail : result.failures()) {
            out.println(fail.service() + ": FAILED [" + fail.error().code() + "] " + fail.error().message());
        }
        String gwPidText = result.gatewayPid().map(p -> " (PID " + p + ")").orElse("");
        switch (result.gatewayOutcome()) {
            case LEFT_RUNNING ->
                out.println("Gateway: left running" + gwPidText + " (pass --all or run 'procomp gateway stop' to stop it)");
            case STOPPED_MANAGED ->
                out.println("Gateway: stopped Managed Gateway" + gwPidText);
            case CLEANED_CRASHED ->
                out.println("Gateway: cleaned up crashed Managed Gateway record" + gwPidText);
            case SPARED_NON_MANAGED ->
                out.println("Gateway: spared non-Managed Gateway" + gwPidText);
            case NOT_RUNNING -> { }
        }
        StringBuilder summary = new StringBuilder();
        summary.append("Summary: ").append(stopped).append(" stopped");
        if (sparedUnmanaged > 0) {
            summary.append(", ").append(sparedUnmanaged).append(" Unmanaged spared");
        }
        if (!result.failures().isEmpty()) {
            summary.append(", ").append(result.failures().size()).append(" failed");
        }
        summary.append(".");
        out.println(summary);
    }

    static void renderInspectText(InspectionReport report, PrintWriter out) {
        renderInspectText(report, java.util.Optional.empty(), java.util.Optional.empty(), out);
    }

    static void renderInspectText(
        InspectionReport report,
        java.util.Optional<ObservedBuildRun> buildRun,
        PrintWriter out
    ) {
        renderInspectText(report, buildRun, java.util.Optional.empty(), out);
    }

    static void renderInspectText(
        InspectionReport report,
        java.util.Optional<ObservedBuildRun> buildRun,
        java.util.Optional<procomp.shell.GitShell.RepositoryStatusRow> gitRow,
        PrintWriter out
    ) {
        out.println("Service:         " + report.service());
        out.println("Port:            " + report.port().map(Object::toString).orElse("-"));
        out.println("Desired Route:   " + report.desiredRoute().orElse("-"));
        out.println("Live Route:      " + report.liveGatewayRoute().orElse("none (no Gateway configured)"));
        out.println("Owner:           " + report.ownership().name()
            + report.provenance().map(p -> " (" + p + ")").orElse(""));
        out.println("State:           " + report.lifecycle().name());
        out.println("Health:          " + report.health().map(Enum::name).orElse("-"));
        out.println("PID:             " + report.pid().map(Object::toString).orElse("-"));
        out.println("Uptime:          " + report.uptime().map(CliFormat::formatDuration).orElse("-"));
        out.println("Stale:           " + (report.stale() ? "YES" : "no"));
        out.println("RSS:             " + report.rssBytes().map(CliFormat::formatBytes).orElse("-"));
        out.println("Private Bytes:   " + report.privateBytes().map(CliFormat::formatBytes).orElse("-"));
        out.println("Command Line:    " + report.commandLine().orElse("-"));
        if (!report.arguments().isEmpty()) {
            out.println("Arguments:       " + String.join(" ", report.arguments()));
        }
        if (report.parentChain().isEmpty()) {
            out.println("Parent Chain:    -");
        } else {
            out.println("Parent Chain:");
            for (ParentProcess parent : report.parentChain()) {
                String label = parent.commandLine()
                    .or(parent::executable)
                    .orElse("(unknown)");
                out.println("  - PID " + parent.pid() + ": " + label);
            }
        }
        out.println("Health Endpoint: " + report.healthEndpoint().orElse("-"));
        out.println("Health Response: " + report.healthResponse());
        out.println("Stdout Log:      " + report.outLogPath());
        out.println("Stderr Log:      " + report.errLogPath());
        if (!report.diagnosticCommands().isEmpty()) {
            out.println("Diagnostic Commands:");
            for (DiagnosticCommand cmd : report.diagnosticCommands()) {
                String suffix = cmd.note().map(n -> "  (" + n + ")").orElse("");
                out.println("  - " + cmd.label() + ": " + cmd.command() + suffix);
            }
        }
        if (buildRun.isPresent()) {
            ObservedBuildRun build = buildRun.get();
            out.println("Build Run:       " + build.displayState().name());
            if (build.record().isPresent()) {
                BuildRunRecord rec = build.record().get();
                if (rec instanceof BuildRunRecord.Running) {
                    out.println("Build PID:       " + rec.pid());
                }
                out.println("Build Started:   " + rec.startedAt());
                switch (rec) {
                    case BuildRunRecord.Running _ -> { }
                    case BuildRunRecord.Succeeded s -> {
                        out.println("Build Finished:  " + s.finishedAt());
                        out.println("Build Exit Code: 0");
                    }
                    case BuildRunRecord.Failed f -> {
                        out.println("Build Finished:  " + f.finishedAt());
                        f.exitCode().ifPresent(c -> out.println("Build Exit Code: " + c));
                        out.println("Build Reason:    " + f.reason());
                    }
                }
                out.println("Build Stdout:    " + rec.stdoutLog());
                out.println("Build Stderr:    " + rec.stderrLog());
            }
        }
        if (gitRow.isPresent()) {
            var git = gitRow.get();
            out.println("Repository:      " + git.repository().name() + " (" + git.repository().root() + ")");
            out.println("Git Status:      " + git.compactDisplay());
            if (git.latestRun().isPresent()) {
                var run = git.latestRun().get();
                var rec = run.record();
                out.println("Git Run:         " + run.effectiveStatus().name() + " (" + rec.operation().cliName() + ")");
                out.println("Git Stdout:      " + rec.stdoutLog());
                out.println("Git Stderr:      " + rec.stderrLog());
            }
        }
    }

    private static void renderInspectJson(
        Project project,
        InspectionReport report,
        java.util.Optional<ObservedBuildRun> buildRun,
        java.util.Optional<procomp.shell.GitShell.RepositoryStatusRow> gitRow,
        PrintWriter out
    ) {
        out.println(Json.stringify(DomainJson.inspectionReport(project, report, buildRun, gitRow)));
    }
}
