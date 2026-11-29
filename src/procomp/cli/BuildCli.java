package procomp.cli;

import procomp.core.common.DomainError;
import procomp.core.common.Json;
import procomp.core.common.JsonValue;
import procomp.core.common.Result;
import procomp.core.project.Project;
import procomp.shell.BuildShell.BuildRequest;
import procomp.shell.BuildShell.BuildResult;
import procomp.shell.BuildShell.BuildServiceOutcome;
import procomp.shell.BuildShell.CancelResult;
import procomp.shell.DomainJson;
import procomp.shell.ProcompRuntime;
import procomp.shell.ports.ProgressObserver;
import procomp.shell.ports.ProgressObserver.ProgressEvent;

import java.io.PrintWriter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * CLI argument parser and output renderer for {@code procomp build}.
 */
public final class BuildCli {

    private static final String USAGE =
        "Usage: procomp build [service...] [--all] [--profile <name>] [--force] [--cancel] [-j|--jobs <n>] [--timeout <seconds>] [--json]";

    public sealed interface Action permits Action.Build, Action.Cancel {
        record Build(
            List<String> services,
            boolean all,
            Optional<String> profile,
            boolean force,
            Optional<Duration> timeout,
            int jobs,
            boolean json
        ) implements Action {}

        record Cancel(
            List<String> services,
            boolean all,
            Optional<String> profile,
            boolean json
        ) implements Action {}
    }

    private BuildCli() {}

    public static Result<Action, String> parse(List<String> args) {
        boolean all = false;
        Optional<String> profile = Optional.empty();
        boolean force = false;
        boolean cancel = false;
        boolean json = false;
        Optional<Duration> timeout = Optional.empty();
        int jobs = procomp.shell.BuildShell.DEFAULT_MAX_CONCURRENCY;
        List<String> services = new ArrayList<>();

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("--all".equals(arg)) {
                all = true;
            } else if ("--force".equals(arg)) {
                force = true;
            } else if ("--cancel".equals(arg)) {
                cancel = true;
            } else if ("--json".equals(arg)) {
                json = true;
            } else if (CliFormat.isProfileOption(arg)) {
                Result<CliFormat.ParsedOption<String>, String> pRes = CliFormat.parseProfileOption(args, i);
                if (pRes instanceof Result.Err<CliFormat.ParsedOption<String>, String>(String msg)) {
                    return Result.err(msg);
                }
                var opt = ((Result.Ok<CliFormat.ParsedOption<String>, String>) pRes).value();
                profile = Optional.of(opt.value());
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
                timeout = Optional.of(opt.value());
                i = opt.nextIndex();
            } else if (arg.startsWith("-")) {
                return Result.err("Unknown option '" + arg + "' for 'build'. " + USAGE);
            } else {
                if (arg.isBlank()) {
                    return Result.err("Service name must not be blank.");
                }
                services.add(arg);
            }
        }

        if (force && cancel) {
            return Result.err("Options '--force' and '--cancel' are mutually exclusive. " + USAGE);
        }
        if (cancel && timeout.isPresent()) {
            return Result.err("Option '--timeout' cannot be combined with '--cancel'. " + USAGE);
        }
        if (all && profile.isPresent()) {
            return Result.err("Options '--all' and '--profile' are mutually exclusive. " + USAGE);
        }
        if (profile.isPresent() && !services.isEmpty()) {
            return Result.err("Option '--profile' cannot be combined with explicit <service> arguments. " + USAGE);
        }
        if (all && !services.isEmpty()) {
            return Result.err("Option '--all' cannot be combined with explicit <service> arguments. " + USAGE);
        }
        if (cancel) {
            return Result.ok(new Action.Cancel(List.copyOf(services), all, profile, json));
        }
        return Result.ok(new Action.Build(List.copyOf(services), all, profile, force, timeout, jobs, json));
    }

    static int execute(Action action, Project project, CliRuntime runtime) {
        return switch (action) {
            case Action.Build b ->
                executeBuild(b.services(), b.all(), b.profile(), b.force(), b.timeout(), b.jobs(), b.json(), project, runtime);
            case Action.Cancel c ->
                executeCancel(c.services(), c.all(), c.profile(), c.json(), project, runtime);
        };
    }

    private static int executeBuild(
        List<String> services,
        boolean all,
        Optional<String> profile,
        boolean force,
        Optional<Duration> timeout,
        int jobs,
        boolean json,
        Project project,
        CliRuntime runtime
    ) {
        Thread callerThread = Thread.currentThread();
        CountDownLatch finishedLatch = new CountDownLatch(1);
        Thread shutdownHook = new Thread(() -> {
            callerThread.interrupt();
            try {
                finishedLatch.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "procomp-build-interrupt");
        boolean hookRegistered = false;
        try {
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            hookRegistered = true;
        } catch (IllegalStateException | SecurityException ignored) {
            // Shutdown already in progress or restricted environment
        }
        try {
            ProcompRuntime effective = json
                ? runtime.runtime()
                : runtime.runtime().withObserver(liveProgressObserver(runtime));
            Result<BuildResult, DomainError> res = effective.buildShell()
                .flatMap(shell -> shell.build(project, new BuildRequest(services, all, profile, force, timeout, jobs)));
            if (res instanceof Result.Err<BuildResult, DomainError>(DomainError err)) {
                runtime.err().println("Error: " + err.format());
                return 1;
            }
            BuildResult result = ((Result.Ok<BuildResult, DomainError>) res).value();
            if (json) {
                runtime.out().println(Json.stringify(DomainJson.buildResult(project, result)));
            } else {
                renderBuildText(result, runtime.out());
            }
            return result.hasFailures() ? 1 : 0;
        } finally {
            finishedLatch.countDown();
            if (hookRegistered) {
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdownHook);
                } catch (IllegalStateException ignored) {
                    // JVM is shutting down
                }
            }
        }
    }

    private static ProgressObserver liveProgressObserver(CliRuntime runtime) {
        ProgressObserver delegate = runtime.runtime().observer();
        return new ProgressObserver() {
            @Override
            public boolean diagnosticsEnabled() {
                return delegate.diagnosticsEnabled();
            }

            @Override
            public void onEvent(ProgressEvent event) {
                if (event instanceof ProgressEvent.StatusMessage(_, String message)) {
                    runtime.out().println(message);
                    runtime.out().flush();
                }
                delegate.onEvent(event);
            }
        };
    }

    private static int executeCancel(
        List<String> services,
        boolean all,
        Optional<String> profile,
        boolean json,
        Project project,
        CliRuntime runtime
    ) {
        Result<procomp.shell.BuildShell, DomainError> shellRes = runtime.buildShell();
        if (shellRes instanceof Result.Err<procomp.shell.BuildShell, DomainError>(DomainError err)) {
            runtime.err().println("Error: " + err.format());
            return 1;
        }
        procomp.shell.BuildShell shell = ((Result.Ok<procomp.shell.BuildShell, DomainError>) shellRes).value();

        Result<List<CancelResult>, DomainError> batchRes = shell.cancelBatch(project, services, all, profile);
        if (batchRes instanceof Result.Err<List<CancelResult>, DomainError>(DomainError err)) {
            runtime.err().println("Error: " + err.format());
            return 1;
        }
        List<CancelResult> results = ((Result.Ok<List<CancelResult>, DomainError>) batchRes).value();

        if (json) {
            List<JsonValue> nodes = new ArrayList<>(results.size());
            for (CancelResult item : results) {
                nodes.add(DomainJson.cancelResult(project, item));
            }
            Map<String, JsonValue> root = new LinkedHashMap<>();
            root.put("project", Json.str(project.name()));
            root.put("results", Json.arr(nodes));
            runtime.out().println(Json.stringify(Json.obj(root)));
        } else if (results.isEmpty()) {
            runtime.out().println("No active Build Runs to cancel.");
        } else {
            for (CancelResult item : results) {
                switch (item.disposition()) {
                    case CANCELLED -> runtime.out().println(item.service() + ": cancelled active Build Run");
                    case CLEARED_UNKNOWN -> runtime.out().println(item.service() + ": cleared UNKNOWN Build Run");
                    case NOT_RUNNING -> runtime.out().println(item.service() + ": no active Build Run to cancel");
                }
            }
        }
        return 0;
    }

    private static void renderBuildText(BuildResult result, PrintWriter out) {
        if (!result.scopeDescription().isBlank()) {
            out.println("Scope: " + result.scopeDescription());
        }
        if (result.outcomes().isEmpty() && result.failures().isEmpty()) {
            out.println("No Services with a configured Builder in scope — nothing to build.");
            return;
        }
        for (BuildServiceOutcome item : result.outcomes()) {
            String elapsed = CliFormat.formatDuration(item.duration());
            out.println(item.service() + ": built with '" + item.builder() + "' in " + elapsed);
        }
        for (procomp.shell.BuildShell.BuildServiceFailure fail : result.failures()) {
            out.println(fail.service() + ": FAILED [" + fail.error().code() + "] " + fail.error().message());
        }
        out.println("Summary: " + result.outcomes().size() + " built"
            + (result.failures().isEmpty() ? "." : ", " + result.failures().size() + " failed."));
    }
}
