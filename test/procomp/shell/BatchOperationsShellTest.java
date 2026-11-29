package procomp.shell;

import procomp.Assert;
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
import procomp.shell.ProcessShell.StartRequest;
import procomp.shell.ProcessShell.StartResult;
import procomp.shell.ProcessShell.StopRequest;
import procomp.shell.ProcessShell.StopResult;
import procomp.shell.StatusShell.EstateStatus;
import procomp.shell.StatusShell.StatusScope;
import procomp.shell.ports.ProgressObserver;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Level 2 seam tests for bounded-parallel batch operations, {@code --profile} / {@code --all} scoping,
 * and {@link StatusScope#LOCAL} scoped Discovery.
 */
public final class BatchOperationsShellTest {

    private static final Instant T0 = Instant.parse("2026-11-29T10:00:00Z");

    private static Project multiServiceProject() {
        Path configPath = Path.of("C:/dev/acme/procomp.json").toAbsolutePath().normalize();
        String json = """
            {
              "project": "acme",
              "runtimes": {
                "svc": { "command": ["java", "-jar", "app.jar"] }
              },
              "profiles": {
                "core": { "local": ["orders", "billing"] }
              },
              "services": {
                "orders": { "port": 9101, "runtime": "svc", "workingDir": "orders" },
                "billing": { "port": 9102, "runtime": "svc", "workingDir": "billing" },
                "shipping": { "port": 9103, "runtime": "svc", "workingDir": "shipping" },
                "notify": { "port": 9104, "runtime": "svc", "workingDir": "notify" }
              }
            }
            """;
        return Assert.assertOk(
            ProjectResolver.resolve(configPath, json, _ -> Result.ok(Optional.empty()), Map.of()),
            "resolve multiServiceProject"
        );
    }

    public static void testStartWithProfileDoesNotMutateRoutingTableAndSupportsAll() {
        Project project = multiServiceProject();
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProcessRunner runner = new FakeProcessRunner(clock);
        FakePortScanner scanner = new FakePortScanner();
        FakeHttpClient http = new FakeHttpClient();
        FakeProjectFiles files = new FakeProjectFiles();
        for (var svc : project.services().values()) {
            files.withDirectory(svc.workingDir());
        }

        ProcessShell processShell = new ProcessShell(store, runner, scanner, http, files, clock, ProgressObserver.noop());
        RoutingShell routingShell = new RoutingShell(store);

        // Start --profile core (orders, billing) while Routing Table remains all REMOTE
        StartResult profStart = Assert.assertOk(
            processShell.start(project, new StartRequest(List.of(), false, Optional.of("core"), true, Duration.ofSeconds(5), 2)),
            "start --profile core"
        );
        Assert.assertEquals(List.of("orders", "billing"), profStart.outcomes().stream().map(o -> o.service()).toList(), "profile targets");
        Assert.assertContains(profStart.scopeDescription(), "Profile 'core'", "scope mentions profile");
        Assert.assertEquals(
            List.of(),
            Assert.assertOk(routingShell.showRoutes(project), "routes unchanged").localServices(),
            "Routing Table must not be mutated by start --profile"
        );

        // Start --all launches remaining shipping + notify and reuses orders + billing
        StartResult allStart = Assert.assertOk(
            processShell.start(project, new StartRequest(List.of(), true, Optional.empty(), true, Duration.ofSeconds(5), 3)),
            "start --all"
        );
        Assert.assertEquals(4, allStart.outcomes().size(), "all 4 services handled");

        // Stop --profile core stops only orders + billing
        StopResult profStop = Assert.assertOk(
            processShell.stop(project, new StopRequest(List.of(), false, Optional.of("core"), false, Duration.ofSeconds(2), 4)),
            "stop --profile core"
        );
        Assert.assertEquals(List.of("orders", "billing"), profStop.outcomes().stream().map(o -> o.service()).toList(), "stopped profile targets");
    }

    public static void testStatusScopeLocalOnlyDiscoversLocalServices() {
        Project project = multiServiceProject();
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProcessRunner runner = new FakeProcessRunner(clock);
        FakePortScanner scanner = new FakePortScanner();
        FakeHttpClient http = new FakeHttpClient();
        FakeProjectFiles files = new FakeProjectFiles();

        RoutingShell routingShell = new RoutingShell(store);
        Assert.assertOk(routingShell.updateRoutes(project, List.of("orders", "billing"), Route.LOCAL), "set local slice");

        StatusShell statusShell = new StatusShell(store, runner, scanner, http, files, clock, ProgressObserver.noop());
        EstateStatus allStatus = Assert.assertOk(statusShell.status(project, StatusScope.ALL), "status all");
        Assert.assertEquals(4, allStatus.services().size(), "ALL scope returns 4 services");

        EstateStatus localStatus = Assert.assertOk(statusShell.status(project, StatusScope.LOCAL), "status local");
        Assert.assertEquals(2, localStatus.services().size(), "LOCAL scope returns only 2 LOCAL services");
        Assert.assertEquals(
            List.of("orders", "billing"),
            localStatus.services().stream().map(StatusShell.ServiceStatusRow::service).toList(),
            "LOCAL scope preserves order"
        );
    }
}
