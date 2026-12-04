package procomp.shell;

import procomp.Assert;
import procomp.core.build.BuildDisplayState;
import procomp.core.build.BuildRunRecord;
import procomp.core.build.BuildStatus;
import procomp.core.build.ObservedBuildRun;
import procomp.core.common.Result;
import procomp.core.project.Project;
import procomp.core.project.ProjectResolver;
import procomp.core.routing.Route;
import procomp.fakes.FakeClock;
import procomp.fakes.FakeHttpClient;
import procomp.fakes.FakePortScanner;
import procomp.fakes.FakeProcessRunner;
import procomp.fakes.FakeProjectFiles;
import procomp.fakes.InMemoryStateStore;
import procomp.shell.BuildShell.BuildRequest;
import procomp.shell.BuildShell.BuildResult;
import procomp.shell.BuildShell.CancelDisposition;
import procomp.shell.BuildShell.CancelResult;
import procomp.shell.LogsShell.LogsRequest;
import procomp.shell.LogsShell.LogsResult;
import procomp.shell.ports.ProcessKey;
import procomp.shell.ports.ProcessRunner.ExitOutcome;
import procomp.shell.ports.ProgressObserver;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class BuildShellTest {

    private static final Instant T0 = Instant.parse("2026-11-23T10:00:00Z");

    private static Project sampleProject() {
        Path configPath = Path.of("C:/dev/acme/procomp.json").toAbsolutePath().normalize();
        String json = """
            {
              "project": "acme",
              "builders": {
                "gradle": { "command": ["./gradlew", ":{{service}}:assemble"] }
              },
              "runtimes": {
                "java": {
                  "command": ["java", "-jar", "{{artifact}}"],
                  "artifactGlob": "build/libs/*.jar"
                }
              },
              "services": {
                "orders": { "port": 9001, "runtime": "java", "builder": "gradle", "workingDir": "orders" },
                "billing": { "port": 9002, "runtime": "java", "builder": "gradle", "workingDir": "billing" },
                "static-app": { "port": 9003, "runtime": "java", "workingDir": "static" }
              }
            }
            """;
        return Assert.assertOk(
            ProjectResolver.resolve(configPath, json, _ -> Result.ok(Optional.empty()), Map.of()),
            "resolve sample project"
        );
    }

    public static void testBuildSucceedsPersistsRecordAndExposesBuildLogs() {
        Project project = sampleProject();
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProcessRunner runner = new FakeProcessRunner(clock).onAttachedExit(req -> {
            store.replaceLog(req.stdoutLog(), "BUILD SUCCESSFUL\n");
            store.replaceLog(req.stderrLog(), "");
            clock.advance(Duration.ofSeconds(3));
            return new ExitOutcome.Exited(0);
        });
        FakeProjectFiles files = new FakeProjectFiles();

        BuildShell shell = new BuildShell(store, runner, files, clock, ProgressObserver.noop());
        BuildResult res = Assert.assertOk(
            shell.build(project, new BuildRequest(List.of("orders"), false, Optional.empty())),
            "build orders"
        );

        Assert.assertEquals(1, res.outcomes().size(), "one build outcome");
        Assert.assertEquals("orders", res.outcomes().get(0).service(), "service name");
        Assert.assertEquals("gradle", res.outcomes().get(0).builder(), "builder name");
        Assert.assertEquals(Duration.ofSeconds(3), res.outcomes().get(0).duration(), "elapsed duration");

        ObservedBuildRun observed = Assert.assertOk(shell.inspectBuild(project, "orders"), "inspect build");
        Assert.assertEquals(BuildDisplayState.SUCCEEDED, observed.displayState(), "display state SUCCEEDED");
        Assert.assertEquals(Optional.of(BuildStatus.SUCCEEDED), observed.status(), "status SUCCEEDED");

        // Build logs are readable via LogsShell with build=true and do not touch runtime logs
        LogsShell logsShell = new LogsShell(store, clock, ProgressObserver.noop());
        LogsResult buildLog = Assert.assertOk(
            logsShell.run(project, new LogsRequest("orders", false, false, 10, false, true)),
            "read build stdout log"
        );
        Assert.assertTrue(buildLog instanceof LogsResult.RawTail, "expected RawTail");
        Assert.assertContains(((LogsResult.RawTail) buildLog).text(), "BUILD SUCCESSFUL", "build stdout content");
        Assert.assertErr(
            logsShell.run(project, new LogsRequest("orders", false, false, 10, false, false)),
            "runtime stdout log must remain untouched"
        );
    }

    public static void testBareBuildTargetsLocalServicesWithBuilderAndContinuesOnError() {
        Project project = sampleProject();
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProcessRunner runner = new FakeProcessRunner(clock).onAttachedExit(req -> {
            if (req.command().contains(":orders:assemble")) {
                return new ExitOutcome.Exited(1);
            }
            return new ExitOutcome.Exited(0);
        });
        FakeProjectFiles files = new FakeProjectFiles();

        RoutingShell routingShell = new RoutingShell(store);
        Assert.assertOk(routingShell.updateRoutes(project, List.of("orders", "billing", "static-app"), Route.LOCAL), "route local");

        BuildShell shell = new BuildShell(store, runner, files, clock, ProgressObserver.noop());
        BuildResult result = Assert.assertOk(
            shell.build(project, new BuildRequest(List.of(), false, Optional.empty())),
            "bare build returns per-service outcomes and failures"
        );
        Assert.assertTrue(result.hasFailures(), "hasFailures must be true when orders fails");
        Assert.assertEquals(1, result.failures().size(), "one build failure (orders)");
        Assert.assertEquals("BUILD_FAILED", result.failures().get(0).error().code(), "BUILD_FAILED code");
        Assert.assertEquals(1, result.outcomes().size(), "billing still succeeded (continue-on-error)");
        Assert.assertEquals("billing", result.outcomes().get(0).service(), "billing succeeded");
        Assert.assertEquals(2, runner.spawnedRequests().size(), "both orders and billing ran");

        ObservedBuildRun ordersObs = Assert.assertOk(shell.inspectBuild(project, "orders"), "inspect orders");
        Assert.assertEquals(BuildDisplayState.FAILED, ordersObs.displayState(), "orders FAILED");
        ObservedBuildRun billingObs = Assert.assertOk(shell.inspectBuild(project, "billing"), "inspect billing");
        Assert.assertEquals(BuildDisplayState.SUCCEEDED, billingObs.displayState(), "billing SUCCEEDED");
        ObservedBuildRun staticObs = Assert.assertOk(shell.inspectBuild(project, "static-app"), "inspect static-app");
        Assert.assertEquals(BuildDisplayState.NO_BUILDER, staticObs.displayState(), "static-app NO_BUILDER");
    }

    public static void testUnknownStateRequiresForceOrCancelAndTimeoutStopsTree() {
        Project project = sampleProject();
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProcessRunner runner = new FakeProcessRunner(clock);
        FakeProjectFiles files = new FakeProjectFiles();

        Path out = store.logPath(project.name(), ProcessKey.build("orders"), false);
        Path errLog = store.logPath(project.name(), ProcessKey.build("orders"), true);
        // Simulate a prior procomp build hard-killed while RUNNING (PID 777 is dead)
        Assert.assertOk(
            store.writeBuildRun(project.name(), "orders", new BuildRunRecord.Running(777L, T0, List.of("./gradlew"), out, errLog)),
            "seed dead RUNNING record"
        );

        BuildShell shell = new BuildShell(store, runner, files, clock, ProgressObserver.noop());
        ObservedBuildRun unknownObs = Assert.assertOk(shell.inspectBuild(project, "orders"), "inspect unknown");
        Assert.assertEquals(BuildDisplayState.UNKNOWN, unknownObs.displayState(), "display state UNKNOWN");

        // Without --force -> recorded as failure
        BuildResult unknownRes = Assert.assertOk(
            shell.build(project, new BuildRequest(List.of("orders"), false, Optional.empty())),
            "must refuse without --force"
        );
        Assert.assertTrue(unknownRes.hasFailures(), "unknown state failure");
        Assert.assertEquals("BUILD_RUN_UNKNOWN", unknownRes.failures().get(0).error().code(), "BUILD_RUN_UNKNOWN code");

        // Cancel clears UNKNOWN to FAILED
        CancelResult cancelled = Assert.assertOk(shell.cancel(project, "orders"), "cancel unknown");
        Assert.assertEquals(CancelDisposition.CLEARED_UNKNOWN, cancelled.disposition(), "CLEARED_UNKNOWN");

        // Timeout stops tree and persists FAILED
        runner.onAttachedExit(_ -> ExitOutcome.TimedOut.INSTANCE);
        BuildResult timeoutRes = Assert.assertOk(
            shell.build(project, new BuildRequest(List.of("orders"), false, Optional.of(Duration.ofSeconds(5)))),
            "must time out"
        );
        Assert.assertTrue(timeoutRes.hasFailures(), "timeout failure");
        Assert.assertEquals("BUILD_TIMED_OUT", timeoutRes.failures().get(0).error().code(), "BUILD_TIMED_OUT code");
        Assert.assertEquals(1, runner.stoppedPids().size(), "stopTree called on timeout");
    }

    public static void testBuildAllAndBareCancelBatch() {
        Project project = sampleProject();
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProcessRunner runner = new FakeProcessRunner(clock).onAttachedExit(_ -> new ExitOutcome.Exited(0));
        FakeProjectFiles files = new FakeProjectFiles();

        BuildShell shell = new BuildShell(store, runner, files, clock, ProgressObserver.noop());
        // Nothing routed LOCAL, but --all builds orders and billing (skips static-app with no builder)
        BuildResult allRes = Assert.assertOk(
            shell.build(project, new BuildRequest(List.of(), true, Optional.empty(), false, Optional.empty(), 2)),
            "build --all"
        );
        Assert.assertEquals(2, allRes.outcomes().size(), "two buildable services");
        Assert.assertEquals(List.of("orders", "billing"), allRes.outcomes().stream().map(o -> o.service()).toList(), "order preserved");

        // Seed one UNKNOWN run and verify bare cancelBatch(all=true) clears it
        Path out = store.logPath(project.name(), ProcessKey.build("orders"), false);
        Path errLog = store.logPath(project.name(), ProcessKey.build("orders"), true);
        Assert.assertOk(
            store.writeBuildRun(project.name(), "orders", new BuildRunRecord.Running(999L, T0, List.of("./gradlew"), out, errLog)),
            "seed unknown"
        );
        List<CancelResult> bareRunning = Assert.assertOk(
            shell.cancelBatch(project, List.of(), false, Optional.empty()),
            "bare cancel skips UNKNOWN"
        );
        Assert.assertEquals(0, bareRunning.size(), "no RUNNING builds");

        List<CancelResult> cancelAll = Assert.assertOk(
            shell.cancelBatch(project, List.of(), true, Optional.empty()),
            "cancel --all clears UNKNOWN"
        );
        Assert.assertEquals(1, cancelAll.size(), "cleared one UNKNOWN build");
        Assert.assertEquals(CancelDisposition.CLEARED_UNKNOWN, cancelAll.get(0).disposition(), "CLEARED_UNKNOWN");
    }

    public static void testStatusShellIncludesArtifactPresentAndBuildStates() {
        Project project = sampleProject();
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProcessRunner runner = new FakeProcessRunner(clock);
        FakeProjectFiles files = new FakeProjectFiles();
        Path ordersWd = project.service("orders").orElseThrow().workingDir();
        files.withFile(ordersWd.resolve("build/libs/orders.jar"), T0);

        StatusShell statusShell = new StatusShell(
            store, runner, new FakePortScanner(), new FakeHttpClient(), files, clock, ProgressObserver.noop()
        );
        StatusShell.EstateStatus estate = Assert.assertOk(statusShell.status(project), "status");
        Assert.assertEquals(BuildDisplayState.ARTIFACT_PRESENT, estate.services().get(0).build().displayState(), "orders ARTIFACT_PRESENT");
        Assert.assertEquals(BuildDisplayState.NOT_BUILT, estate.services().get(1).build().displayState(), "billing NOT_BUILT");
        Assert.assertEquals(BuildDisplayState.NO_BUILDER, estate.services().get(2).build().displayState(), "static-app NO_BUILDER");
    }

    public static void testNewerArtifactAfterFailedBuildShowsArtifactPresent() {
        Project project = sampleProject();
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProcessRunner runner = new FakeProcessRunner(clock).onAttachedExit(_ -> {
            clock.advance(Duration.ofSeconds(5));
            return new ExitOutcome.Exited(1);
        });
        FakeProjectFiles files = new FakeProjectFiles();
        Path ordersJar = project.service("orders").orElseThrow().workingDir().resolve("build/libs/orders.jar");

        // Pre-existing artifact from before the failed build
        files.withFile(ordersJar, T0.minusSeconds(10));

        BuildShell buildShell = new BuildShell(store, runner, files, clock, ProgressObserver.noop());
        BuildResult result = Assert.assertOk(
            buildShell.build(project, new BuildRequest(List.of("orders"), false, Optional.empty())),
            "build orders returns failure outcome"
        );
        Assert.assertTrue(result.hasFailures(), "hasFailures must be true");
        Assert.assertEquals("BUILD_FAILED", result.failures().get(0).error().code(), "BUILD_FAILED code");

        // Older artifact does not hide FAILED
        ObservedBuildRun failedObs = Assert.assertOk(buildShell.inspectBuild(project, "orders"), "inspect failed");
        Assert.assertEquals(BuildDisplayState.FAILED, failedObs.displayState(), "older artifact still FAILED");

        // Developer builds externally or copies a pre-built JAR after the failed build finished
        files.withFile(ordersJar, clock.now().plusSeconds(2));

        ObservedBuildRun recoveredObs = Assert.assertOk(buildShell.inspectBuild(project, "orders"), "inspect recovered");
        Assert.assertEquals(BuildDisplayState.ARTIFACT_PRESENT, recoveredObs.displayState(), "newer artifact shows ARTIFACT_PRESENT");
        Assert.assertEquals(Optional.of(BuildStatus.FAILED), recoveredObs.status(), "retains prior FAILED build status");
        Assert.assertTrue(recoveredObs.record().isPresent(), "retains prior build record");

        StatusShell statusShell = new StatusShell(
            store, runner, new FakePortScanner(), new FakeHttpClient(), files, clock, ProgressObserver.noop()
        );
        StatusShell.EstateStatus estate = Assert.assertOk(statusShell.status(project), "status after external artifact");
        Assert.assertEquals(
            BuildDisplayState.ARTIFACT_PRESENT,
            estate.services().get(0).build().displayState(),
            "status reports ARTIFACT_PRESENT"
        );
    }
}
