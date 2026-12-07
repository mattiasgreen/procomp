package procomp.web;

import procomp.Assert;
import procomp.core.common.Json;
import procomp.core.common.JsonValue;
import procomp.core.common.Result;
import procomp.core.project.Project;
import procomp.core.project.ProjectResolver;
import procomp.core.routing.Route;
import procomp.fakes.FakeClock;
import procomp.fakes.FakeHttpClient;
import procomp.fakes.FakePortScanner;
import procomp.fakes.FakeProcessRunner;
import procomp.fakes.FakeProjectFiles;
import procomp.fakes.InMemoryConfigSource;
import procomp.fakes.InMemoryStateStore;
import procomp.shell.ProcompRuntime;
import procomp.shell.RoutingShell;
import procomp.shell.ports.ProcessRunner.ExitOutcome;
import procomp.web.ApiRouter.ApiRequest;
import procomp.web.ApiRouter.ApiResponse;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Level 2 tests for {@link ApiRouter} scoped status, async batch build endpoints,
 * and non-blocking per-target coordination.
 */
public final class BatchApiRouterTest {

    private static final Instant T0 = Instant.parse("2026-11-29T10:00:00Z");

    private static final String CONFIG_JSON = """
        {
          "project": "acme",
          "builders": {
            "gradle": { "command": ["./gradlew", ":{{service}}:assemble"] }
          },
          "runtimes": {
            "java": { "command": ["java", "-jar", "app.jar"] }
          },
          "profiles": {
            "core": { "local": ["orders"] }
          },
          "services": {
            "orders": { "port": 9201, "runtime": "java", "builder": "gradle", "workingDir": "orders" },
            "billing": { "port": 9202, "runtime": "java", "builder": "gradle", "workingDir": "billing" }
          }
        }
        """;

    private static Map<String, String> mutatingHeaders() {
        return Map.of(
            "Host", "127.0.0.1:9090",
            "Origin", "http://127.0.0.1:9090",
            "X-Procomp-Request", "1"
        );
    }

    private static Map<String, String> getHeaders() {
        return Map.of("Host", "127.0.0.1:9090");
    }

    public static void testStatusScopeLocalAndBatchBuildAccepted() throws Exception {
        Path configPath = Path.of("C:/dev/acme/procomp.json").toAbsolutePath().normalize();
        InMemoryConfigSource configSource = new InMemoryConfigSource(configPath.getParent())
            .withFile(configPath, CONFIG_JSON);
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        CountDownLatch buildDone = new CountDownLatch(2);
        FakeProcessRunner runner = new FakeProcessRunner(clock).onAttachedExit(_ -> {
            buildDone.countDown();
            return new ExitOutcome.Exited(0);
        });
        FakeProjectFiles files = new FakeProjectFiles();
        Project project = Assert.assertOk(
            ProjectResolver.resolve(configPath, CONFIG_JSON, _ -> Result.ok(Optional.empty()), Map.of()),
            "resolve project"
        );
        Assert.assertOk(new RoutingShell(store).updateRoutes(project, List.of("orders"), Route.LOCAL), "route orders local");

        ProcompRuntime runtime = ProcompRuntime.builder()
            .configSource(configSource)
            .stateStore(store)
            .processRunner(runner)
            .portScanner(new FakePortScanner())
            .httpClient(new FakeHttpClient())
            .projectFiles(files)
            .clock(clock)
            .build();
        LiveProjectHolder holder = new LiveProjectHolder(
            Assert.assertOk(runtime.projectLoader(), "projectLoader"),
            Optional.of(configPath)
        );
        ApiRouter router = new ApiRouter(runtime, holder, 9090, Duration.ofMillis(10), Runnable::run);

        // GET /api/status?scope=local returns only orders
        ApiResponse localResp = router.handle(new ApiRequest("GET", "/api/status", "scope=local", getHeaders(), ""));
        Assert.assertEquals(200, localResp.statusCode(), "status 200");
        JsonValue.JsonObject localRoot = (JsonValue.JsonObject) Assert.assertOk(Json.parse(localResp.body()), "parse local status");
        Assert.assertEquals("local", ((JsonValue.JsonString) localRoot.get("scope").orElseThrow()).value(), "scope=local");
        Assert.assertTrue(((JsonValue.JsonBoolean) localRoot.get("gitIncluded").orElseThrow()).value(), "gitIncluded defaults to true");

        // GET /api/status?scope=local&includeGit=false omits git observation and sets gitIncluded=false
        ApiResponse fastResp = router.handle(new ApiRequest("GET", "/api/status", "scope=local&includeGit=false", getHeaders(), ""));
        Assert.assertEquals(200, fastResp.statusCode(), "fast status 200");
        JsonValue.JsonObject fastRoot = (JsonValue.JsonObject) Assert.assertOk(Json.parse(fastResp.body()), "parse fast status");
        Assert.assertFalse(((JsonValue.JsonBoolean) fastRoot.get("gitIncluded").orElseThrow()).value(), "gitIncluded=false");

        // Invalid includeGit query value returns 400
        ApiResponse badIncludeGit = router.handle(new ApiRequest("GET", "/api/status", "includeGit=maybe", getHeaders(), ""));
        Assert.assertEquals(400, badIncludeGit.statusCode(), "invalid includeGit returns 400");
        JsonValue.JsonObject buildInfo = (JsonValue.JsonObject) localRoot.get("buildInfo").orElseThrow();
        Assert.assertFalse(((JsonValue.JsonString) buildInfo.get("commit").orElseThrow()).value().isBlank(), "buildInfo.commit present");
        Assert.assertTrue(buildInfo.get("buildTime").isPresent(), "buildInfo.buildTime key present");
        JsonValue.JsonObject data = (JsonValue.JsonObject) localRoot.get("data").orElseThrow();
        JsonValue.JsonArray services = (JsonValue.JsonArray) data.get("services").orElseThrow();
        Assert.assertEquals(1, services.elements().size(), "only 1 LOCAL service returned");

        // POST /api/builds/start with all=true returns 202 Accepted with both buildable services
        ApiResponse buildResp = router.handle(new ApiRequest(
            "POST", "/api/builds/start", "", mutatingHeaders(), "{\"all\":true}"
        ));
        Assert.assertEquals(202, buildResp.statusCode(), "batch build returns 202");
        Assert.assertTrue(buildDone.await(5, TimeUnit.SECONDS), "both builds executed");
        JsonValue.JsonObject buildRoot = (JsonValue.JsonObject) Assert.assertOk(Json.parse(buildResp.body()), "parse build resp");
        Assert.assertEquals("procomp --config " + configPath + " build --all",
            ((JsonValue.JsonString) buildRoot.get("cliCommand").orElseThrow()).value(),
            "verbatim cliCommand");
    }

    public static void testPerTargetGuardRejectsDuplicateButDoesNotBlockUnrelatedService() {
        Path configPath = Path.of("C:/dev/acme/procomp.json").toAbsolutePath().normalize();
        InMemoryConfigSource configSource = new InMemoryConfigSource(configPath.getParent())
            .withFile(configPath, CONFIG_JSON);
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProcessRunner runner = new FakeProcessRunner(clock);
        FakeProjectFiles files = new FakeProjectFiles();
        Project project = Assert.assertOk(
            ProjectResolver.resolve(configPath, CONFIG_JSON, _ -> Result.ok(Optional.empty()), Map.of()),
            "resolve project"
        );
        for (var svc : project.services().values()) {
            files.withDirectory(svc.workingDir());
        }

        ProcompRuntime runtime = ProcompRuntime.builder()
            .configSource(configSource)
            .stateStore(store)
            .processRunner(runner)
            .portScanner(new FakePortScanner())
            .httpClient(new FakeHttpClient())
            .projectFiles(files)
            .clock(clock)
            .build();
        LiveProjectHolder holder = new LiveProjectHolder(
            Assert.assertOk(runtime.projectLoader(), "projectLoader"),
            Optional.of(configPath)
        );
        ApiRouter router = new ApiRouter(runtime, holder, 9090);

        // Simulate an in-flight start on 'orders'
        Assert.assertTrue(runtime.coordinator().tryAcquireServiceProcess("acme", "orders", "start").isEmpty(), "acquire orders");
        try {
            // Concurrent start on same service 'orders' is rejected cleanly
            ApiResponse conflictResp = router.handle(new ApiRequest(
                "POST", "/api/services/start", "", mutatingHeaders(), "{\"services\":[\"orders\"],\"detach\":true}"
            ));
            Assert.assertTrue(conflictResp.statusCode() >= 400, "duplicate start on orders rejected");

            // Concurrent route edit on 'billing' succeeds immediately without blocking!
            ApiResponse routeResp = router.handle(new ApiRequest(
                "PUT", "/api/routes", "", mutatingHeaders(), "{\"services\":[\"billing\"],\"route\":\"LOCAL\"}"
            ));
            Assert.assertEquals(200, routeResp.statusCode(), "route edit on billing not blocked by orders start");

            // Concurrent start on unrelated 'billing' succeeds immediately without blocking!
            ApiResponse billingStartResp = router.handle(new ApiRequest(
                "POST", "/api/services/start", "", mutatingHeaders(), "{\"services\":[\"billing\"],\"detach\":true}"
            ));
            Assert.assertEquals(200, billingStartResp.statusCode(), "start on billing not blocked by orders start");
        } finally {
            runtime.coordinator().releaseServiceProcess("acme", "orders");
        }
    }

    public static void testStatusExposesActiveBuildAndGitOperationsFromCoordinator() {
        Path configPath = Path.of("C:/dev/acme/procomp.json").toAbsolutePath().normalize();
        InMemoryConfigSource configSource = new InMemoryConfigSource(configPath.getParent())
            .withFile(configPath, CONFIG_JSON);
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProcessRunner runner = new FakeProcessRunner(clock);
        FakeProjectFiles files = new FakeProjectFiles();
        Project project = Assert.assertOk(
            ProjectResolver.resolve(configPath, CONFIG_JSON, _ -> Result.ok(Optional.empty()), Map.of()),
            "resolve project"
        );
        for (var svc : project.services().values()) {
            files.withDirectory(svc.workingDir());
        }

        ProcompRuntime runtime = ProcompRuntime.builder()
            .configSource(configSource)
            .stateStore(store)
            .processRunner(runner)
            .portScanner(new FakePortScanner())
            .httpClient(new FakeHttpClient())
            .projectFiles(files)
            .clock(clock)
            .build();
        LiveProjectHolder holder = new LiveProjectHolder(
            Assert.assertOk(runtime.projectLoader(), "projectLoader"),
            Optional.of(configPath)
        );
        ApiRouter router = new ApiRouter(runtime, holder, 9090);

        Assert.assertTrue(runtime.coordinator().tryAcquireServiceBuild("acme", "orders", "build").isEmpty(), "acquire orders build");
        Assert.assertTrue(runtime.coordinator().tryAcquireServiceBuild("acme", "billing", "build").isEmpty(), "acquire billing build");
        Assert.assertTrue(runtime.coordinator().tryAcquireRepositoryGit("acme", "orders-repo", "fetch").isEmpty(), "acquire git repo");
        try {
            ApiResponse statusResp = router.handle(new ApiRequest("GET", "/api/status", "", Map.of("Host", "127.0.0.1:9090"), ""));
            Assert.assertEquals(200, statusResp.statusCode(), "status ok");
            JsonValue.JsonObject root = (JsonValue.JsonObject) Assert.assertOk(Json.parse(statusResp.body()), "parse status");
            JsonValue.JsonObject activeOps = (JsonValue.JsonObject) root.get("activeOperations").orElseThrow();
            JsonValue.JsonArray builds = (JsonValue.JsonArray) activeOps.get("builds").orElseThrow();
            JsonValue.JsonArray git = (JsonValue.JsonArray) activeOps.get("git").orElseThrow();
            Assert.assertEquals(2, builds.elements().size(), "both queued/running builds reported");
            Assert.assertEquals("billing", ((JsonValue.JsonString) builds.elements().get(0)).value(), "sorted first build");
            Assert.assertEquals("orders", ((JsonValue.JsonString) builds.elements().get(1)).value(), "sorted second build");
            Assert.assertEquals(1, git.elements().size(), "active git repo reported");
            Assert.assertEquals("orders-repo", ((JsonValue.JsonString) git.elements().get(0)).value(), "active git repo name");

            runtime.coordinator().releaseServiceBuild("acme", "billing");
            ApiResponse afterPartial = router.handle(new ApiRequest("GET", "/api/status", "", Map.of("Host", "127.0.0.1:9090"), ""));
            JsonValue.JsonObject rootAfter = (JsonValue.JsonObject) Assert.assertOk(Json.parse(afterPartial.body()), "parse status after release");
            JsonValue.JsonArray buildsAfter = (JsonValue.JsonArray) ((JsonValue.JsonObject) rootAfter.get("activeOperations").orElseThrow()).get("builds").orElseThrow();
            Assert.assertEquals(1, buildsAfter.elements().size(), "only remaining build reported after per-target release");
            Assert.assertEquals("orders", ((JsonValue.JsonString) buildsAfter.elements().get(0)).value(), "remaining build");
        } finally {
            runtime.coordinator().releaseServiceBuild("acme", "orders");
            runtime.coordinator().releaseServiceBuild("acme", "billing");
            runtime.coordinator().releaseRepositoryGit("acme", "orders-repo");
        }
    }

    public static void testOperationsEndpointReturnsActiveOperationsWithoutDiscovery() {
        Path configPath = Path.of("C:/dev/acme/procomp.json").toAbsolutePath().normalize();
        InMemoryConfigSource configSource = new InMemoryConfigSource(configPath.getParent())
            .withFile(configPath, CONFIG_JSON);
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);

        ProcompRuntime runtime = ProcompRuntime.builder()
            .configSource(configSource)
            .stateStore(store)
            .processRunner(new FakeProcessRunner(clock))
            .portScanner(new FakePortScanner())
            .httpClient(new FakeHttpClient())
            .projectFiles(new FakeProjectFiles())
            .clock(clock)
            .build();
        LiveProjectHolder holder = new LiveProjectHolder(
            Assert.assertOk(runtime.projectLoader(), "projectLoader"),
            Optional.of(configPath)
        );
        ApiRouter router = new ApiRouter(runtime, holder, 9090);

        // Non-GET rejected with 405
        ApiResponse badMethod = router.handle(new ApiRequest("POST", "/api/operations", "", mutatingHeaders(), ""));
        Assert.assertEquals(405, badMethod.statusCode(), "POST /api/operations returns 405");

        Assert.assertTrue(runtime.coordinator().tryAcquireServiceBuild("acme", "orders", "build").isEmpty(), "acquire build");
        Assert.assertTrue(runtime.coordinator().tryAcquireRepositoryGit("acme", "orders-repo", "fetch").isEmpty(), "acquire git");
        Assert.assertTrue(runtime.coordinator().tryAcquireServiceProcess("acme", "billing", "start").isEmpty(), "acquire process");
        try {
            ApiResponse resp = router.handle(new ApiRequest("GET", "/api/operations", "", getHeaders(), ""));
            Assert.assertEquals(200, resp.statusCode(), "GET /api/operations returns 200");
            JsonValue.JsonObject root = (JsonValue.JsonObject) Assert.assertOk(Json.parse(resp.body()), "parse ops");
            JsonValue.JsonObject data = (JsonValue.JsonObject) root.get("data").orElseThrow();
            Assert.assertEquals(1, ((JsonValue.JsonArray) data.get("builds").orElseThrow()).elements().size(), "1 build");
            Assert.assertEquals(1, ((JsonValue.JsonArray) data.get("git").orElseThrow()).elements().size(), "1 git");
            Assert.assertEquals(1, ((JsonValue.JsonArray) data.get("processes").orElseThrow()).elements().size(), "1 process");
        } finally {
            runtime.coordinator().releaseServiceBuild("acme", "orders");
            runtime.coordinator().releaseRepositoryGit("acme", "orders-repo");
            runtime.coordinator().releaseServiceProcess("acme", "billing");
        }
    }

    public static void testStartStreamMetaIncludesResolvedLocalTargetsAndReleasesGuardsBeforeDone() {
        Path configPath = Path.of("C:/dev/acme/procomp.json").toAbsolutePath().normalize();
        InMemoryConfigSource configSource = new InMemoryConfigSource(configPath.getParent())
            .withFile(configPath, CONFIG_JSON);
        InMemoryStateStore store = new InMemoryStateStore();
        FakeClock clock = new FakeClock(T0);
        FakeProjectFiles files = new FakeProjectFiles();
        Project project = Assert.assertOk(
            ProjectResolver.resolve(configPath, CONFIG_JSON, _ -> Result.ok(Optional.empty()), Map.of()),
            "resolve project"
        );
        for (var svc : project.services().values()) {
            files.withDirectory(svc.workingDir());
        }
        Assert.assertOk(new RoutingShell(store).updateRoutes(project, List.of("orders"), Route.LOCAL), "route orders local");

        ProcompRuntime runtime = ProcompRuntime.builder()
            .configSource(configSource)
            .stateStore(store)
            .processRunner(new FakeProcessRunner(clock))
            .portScanner(new FakePortScanner())
            .httpClient(new FakeHttpClient())
            .projectFiles(files)
            .clock(clock)
            .build();
        LiveProjectHolder holder = new LiveProjectHolder(
            Assert.assertOk(runtime.projectLoader(), "projectLoader"),
            Optional.of(configPath)
        );
        ApiRouter router = new ApiRouter(runtime, holder, 9090);

        List<String> events = new java.util.ArrayList<>();
        List<List<String>> activeAtDone = new java.util.ArrayList<>();
        List<String> metaPayloads = new java.util.ArrayList<>();
        router.handleSse(
            new ApiRequest("POST", "/api/services/start/stream", "", mutatingHeaders(), "{\"services\":[],\"detach\":true}"),
            new ApiRouter.SseSink() {
                @Override
                public boolean send(String eventName, String data) {
                    events.add(eventName);
                    if ("meta".equals(eventName)) {
                        metaPayloads.add(data);
                    }
                    if ("done".equals(eventName)) {
                        activeAtDone.add(runtime.coordinator().activeServiceProcesses("acme"));
                    }
                    return true;
                }

                @Override
                public boolean isOpen() {
                    return true;
                }

                @Override
                public void close() {}
            }
        );

        Assert.assertTrue(events.contains("meta") && events.contains("done"), "meta and done sent");
        JsonValue.JsonObject meta = (JsonValue.JsonObject) Assert.assertOk(Json.parse(metaPayloads.get(0)), "parse meta");
        JsonValue.JsonArray targets = (JsonValue.JsonArray) meta.get("targets").orElseThrow();
        Assert.assertEquals(1, targets.elements().size(), "only LOCAL target resolved");
        Assert.assertEquals("orders", ((JsonValue.JsonString) targets.elements().get(0)).value(), "orders target");
        Assert.assertEquals(1, activeAtDone.size(), "done observed");
        Assert.assertTrue(activeAtDone.get(0).isEmpty(), "process guards already released before done event");
    }
}
