package procomp.shell;

import procomp.Assert;
import procomp.core.common.DomainError;
import procomp.core.common.Json;
import procomp.core.common.JsonValue;
import procomp.core.common.Result;
import procomp.core.gateway.GatewaySyncStatus;
import procomp.core.process.HealthStatus;
import procomp.core.process.Ownership;
import procomp.core.process.ProcessLifecycleState;
import procomp.core.project.Project;
import procomp.core.routing.Route;
import procomp.fakes.FakeClock;
import procomp.fakes.FakeHttpClient;
import procomp.fakes.FakePortScanner;
import procomp.fakes.FakeProcessRunner;
import procomp.fakes.FakeProjectFiles;
import procomp.fakes.InMemoryConfigSource;
import procomp.fakes.InMemoryStateStore;
import procomp.fakes.RecordingObserver;
import procomp.shell.ports.HttpClient.HttpResponseData;
import procomp.core.process.ManagedProcessRecord;
import procomp.core.process.ObservedProcess;
import procomp.core.process.ParentProcess;
import procomp.shell.ports.ProcessKey;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class StatusShellTest {

    public static void testStatusHandlesProjectWithoutGatewayAndPreservesServiceOrder() {
        Path root = Path.of("C:/work/nogw").toAbsolutePath().normalize();
        var configSource = new InMemoryConfigSource(root)
            .withFile(root.resolve("procomp.json"), """
                {
                  "project": "nogw",
                  "runtimes": {
                    "java": { "command": ["java", "-jar", "app.jar"] }
                  },
                  "services": {
                    "zebra": { "runtime": "java", "port": 9001, "workingDir": "." },
                    "alpha": { "runtime": "java", "port": 9002, "workingDir": "." }
                  }
                }
                """);
        Project project = Assert.assertOk(new ProjectLoader(configSource).load(Optional.empty()), "project loads");
        var stateStore = new InMemoryStateStore();
        var clock = new FakeClock(Instant.parse("2026-11-20T12:00:00Z"));
        var processRunner = new FakeProcessRunner(clock);
        var portScanner = new FakePortScanner();
        var httpClient = new FakeHttpClient();
        var projectFiles = new FakeProjectFiles();

        Assert.assertOk(new RoutingShell(stateStore).updateRoutes(project, List.of("alpha"), Route.LOCAL), "route alpha local");

        StatusShell statusShell = new StatusShell(stateStore, processRunner, portScanner, httpClient, projectFiles, clock);
        StatusShell.EstateStatus status = Assert.assertOk(statusShell.status(project), "status without gateway succeeds");

        Assert.assertEquals("nogw", status.project(), "project name");
        Assert.assertFalse(status.gateway().configured(), "gateway not configured");
        Assert.assertEquals(Optional.empty(), status.gateway().report(), "empty gateway report");

        Assert.assertEquals(2, status.services().size(), "two services in order");
        StatusShell.ServiceStatusRow row0 = status.services().get(0);
        Assert.assertEquals("zebra", row0.service(), "preserves project order: zebra first");
        Assert.assertEquals(Route.REMOTE, row0.route(), "zebra route REMOTE");
        Assert.assertEquals(Ownership.NONE, row0.ownership(), "zebra owner NONE");
        Assert.assertEquals(ProcessLifecycleState.STOPPED, row0.lifecycle(), "zebra lifecycle STOPPED");
        Assert.assertEquals(Optional.empty(), row0.health(), "zebra health empty");
        Assert.assertEquals(Optional.of(9001), row0.port(), "zebra port");
        Assert.assertEquals(Optional.empty(), row0.pid(), "zebra pid empty");
        Assert.assertEquals(Optional.empty(), row0.uptime(), "zebra uptime empty");
        Assert.assertFalse(row0.stale(), "zebra not stale");

        StatusShell.ServiceStatusRow row1 = status.services().get(1);
        Assert.assertEquals("alpha", row1.service(), "alpha second");
        Assert.assertEquals(Route.LOCAL, row1.route(), "alpha route LOCAL");
    }

    public static void testStatusComposesMultiServiceEstateAndGatewaySyncStatesReadOnly() {
        Path root = Path.of("C:/work/acme").toAbsolutePath().normalize();
        Project project = loadRichProject(root, "top-secret-estate");
        var stateStore = new InMemoryStateStore();
        var clock = new FakeClock(Instant.parse("2026-11-20T12:00:00Z"));
        var processRunner = new FakeProcessRunner(clock);
        var portScanner = new FakePortScanner();
        var httpClient = new FakeHttpClient();
        var projectFiles = new FakeProjectFiles()
            .withDirectory(root.resolve("orders"))
            .withDirectory(root.resolve("billing"))
            .withFile(root.resolve("orders/build/libs/orders-1.0.jar"), Instant.parse("2026-11-20T11:55:00Z"));
        var observer = new RecordingObserver();

        // Routing: orders & payments LOCAL; billing & gateway-uncloned REMOTE
        Assert.assertOk(new RoutingShell(stateStore).updateRoutes(project, List.of("orders", "payments"), Route.LOCAL), "route local slice");

        // 1. orders: LOCAL + MANAGED + HEALTHY + STALE (started 11:45 with artifact 11:40; newer jar 11:55)
        Assert.assertOk(stateStore.writeManagedProcess("acme", ProcessKey.service("orders"), new ManagedProcessRecord.Running(
            4100L,
            Instant.parse("2026-11-20T11:45:00Z"),
            List.of("java", "-jar", "orders-1.0.jar"),
            Optional.of(Instant.parse("2026-11-20T11:40:00Z")),
            stateStore.logPath("acme", ProcessKey.service("orders"), false),
            stateStore.logPath("acme", ProcessKey.service("orders"), true)
        )), "seed orders managed");
        processRunner.registerProcess(new ObservedProcess(
            4100L, true, Optional.of(Instant.parse("2026-11-20T11:45:00Z")),
            Optional.of("java -jar orders-1.0.jar"), List.of(), List.of(), Optional.empty(), Optional.of("java")
        ));
        httpClient.stubGet(URI.create("http://127.0.0.1:9001/actuator/health"), 200, "UP");

        // 2. billing: REMOTE + UNMANAGED (IDE) + HEALTHY
        portScanner.bind(9002, 5200L);
        processRunner.registerProcess(new ObservedProcess(
            5200L, true, Optional.of(Instant.parse("2026-11-20T11:58:00Z")),
            Optional.of("java -jar billing.jar"), List.of(),
            List.of(new ParentProcess(10L, Optional.of("idea64.exe"), Optional.of("idea64.exe"))),
            Optional.empty(), Optional.of("java")
        ));
        httpClient.stubGet(URI.create("http://127.0.0.1:9002/actuator/health"), 200, "UP");

        // 3. payments: LOCAL + CONFLICT (non-IDE listener failing health check)
        portScanner.bind(9003, 6300L);
        processRunner.registerProcess(new ObservedProcess(
            6300L, true, Optional.of(Instant.parse("2026-11-20T11:30:00Z")),
            Optional.of("python -m http.server 9003"), List.of(),
            List.of(new ParentProcess(11L, Optional.of("bash"), Optional.of("bash"))),
            Optional.empty(), Optional.of("python")
        ));

        // 4. inventory: REMOTE + CRASHED (Managed record whose PID is dead)
        Assert.assertOk(stateStore.writeManagedProcess("acme", ProcessKey.service("inventory"), new ManagedProcessRecord.Running(
            7400L,
            Instant.parse("2026-11-20T11:10:00Z"),
            List.of("java", "-jar", "inventory.jar"),
            Optional.empty(),
            stateStore.logPath("acme", ProcessKey.service("inventory"), false),
            stateStore.logPath("acme", ProcessKey.service("inventory"), true)
        )), "seed crashed inventory");

        // 5. shipping: REMOTE + NONE + STOPPED (and uncloned repo directory absent on disk)

        StatusShell statusShell = new StatusShell(stateStore, processRunner, portScanner, httpClient, projectFiles, clock, observer);

        // Phase A: Gateway OFFLINE
        StatusShell.EstateStatus offline = Assert.assertOk(statusShell.status(project), "status with offline gateway");
        Assert.assertTrue(offline.gateway().configured(), "gateway configured");
        GatewayShell.GatewayStatusReport offlineGw = offline.gateway().report().orElseThrow();
        Assert.assertEquals(8080, offlineGw.gateway().port(), "gateway port 8080");
        Assert.assertEquals(Ownership.NONE, offlineGw.discovery().ownership(), "gateway owner NONE");
        Assert.assertEquals(ProcessLifecycleState.STOPPED, offlineGw.discovery().lifecycle(), "gateway STOPPED");
        Assert.assertEquals(Optional.empty(), offlineGw.discovery().health(), "gateway health empty");
        Assert.assertEquals(GatewaySyncStatus.OFFLINE, offlineGw.drift().syncStatus(), "gateway OFFLINE");
        Assert.assertEquals(5, offline.services().size(), "all 5 services reported in order");

        StatusShell.ServiceStatusRow ordersRow = offline.services().get(0);
        Assert.assertEquals("orders", ordersRow.service(), "orders first");
        Assert.assertEquals(Route.LOCAL, ordersRow.route(), "orders LOCAL");
        Assert.assertEquals(Ownership.MANAGED, ordersRow.ownership(), "orders MANAGED");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, ordersRow.lifecycle(), "orders RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), ordersRow.health(), "orders HEALTHY");
        Assert.assertEquals(Optional.of(9001), ordersRow.port(), "orders port");
        Assert.assertEquals(Optional.of(4100L), ordersRow.pid(), "orders pid");
        Assert.assertEquals(Optional.of(Duration.ofMinutes(15)), ordersRow.uptime(), "orders uptime");
        Assert.assertTrue(ordersRow.stale(), "orders stale");

        StatusShell.ServiceStatusRow billingRow = offline.services().get(1);
        Assert.assertEquals("billing", billingRow.service(), "billing second");
        Assert.assertEquals(Route.REMOTE, billingRow.route(), "billing REMOTE");
        Assert.assertEquals(Ownership.UNMANAGED, billingRow.ownership(), "billing UNMANAGED");
        Assert.assertEquals(Optional.of("IDE"), billingRow.provenance(), "billing provenance IDE");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, billingRow.lifecycle(), "billing RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), billingRow.health(), "billing HEALTHY");
        Assert.assertEquals(Optional.of(Duration.ofMinutes(2)), billingRow.uptime(), "billing uptime");
        Assert.assertFalse(billingRow.stale(), "billing not stale");

        StatusShell.ServiceStatusRow paymentsRow = offline.services().get(2);
        Assert.assertEquals("payments", paymentsRow.service(), "payments third");
        Assert.assertEquals(Route.LOCAL, paymentsRow.route(), "payments LOCAL");
        Assert.assertEquals(Ownership.CONFLICT, paymentsRow.ownership(), "payments CONFLICT");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, paymentsRow.lifecycle(), "payments conflict lifecycle RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.UNHEALTHY), paymentsRow.health(), "payments conflict health UNHEALTHY");
        Assert.assertEquals(Optional.of(6300L), paymentsRow.pid(), "payments conflict pid");

        StatusShell.ServiceStatusRow inventoryRow = offline.services().get(3);
        Assert.assertEquals("inventory", inventoryRow.service(), "inventory fourth");
        Assert.assertEquals(Route.REMOTE, inventoryRow.route(), "inventory REMOTE");
        Assert.assertEquals(Ownership.MANAGED, inventoryRow.ownership(), "inventory MANAGED");
        Assert.assertEquals(ProcessLifecycleState.CRASHED, inventoryRow.lifecycle(), "inventory CRASHED");
        Assert.assertEquals(Optional.empty(), inventoryRow.health(), "inventory crashed has no health");
        Assert.assertEquals(Optional.of(7400L), inventoryRow.pid(), "inventory crashed pid retained");
        Assert.assertEquals(Optional.empty(), inventoryRow.uptime(), "crashed has no uptime");
        Assert.assertFalse(inventoryRow.stale(), "crashed not stale");

        StatusShell.ServiceStatusRow shippingRow = offline.services().get(4);
        Assert.assertEquals("shipping", shippingRow.service(), "shipping fifth");
        Assert.assertEquals(Route.REMOTE, shippingRow.route(), "shipping REMOTE");
        Assert.assertEquals(Ownership.NONE, shippingRow.ownership(), "shipping NONE");
        Assert.assertEquals(ProcessLifecycleState.STOPPED, shippingRow.lifecycle(), "shipping STOPPED");
        Assert.assertEquals(Optional.empty(), shippingRow.health(), "shipping stopped has no health");

        // Phase B: Gateway MANAGED + HEALTHY + DRIFTED -> reconcile -> IN_SYNC
        Assert.assertOk(stateStore.writeManagedProcess("acme", ProcessKey.gateway(), new ManagedProcessRecord.Running(
            8100L, Instant.parse("2026-11-20T11:50:00Z"), List.of("java", "-jar", "wiremock.jar"),
            Optional.empty(), stateStore.logPath("acme", ProcessKey.gateway(), false),
            stateStore.logPath("acme", ProcessKey.gateway(), true)
        )), "seed gateway managed");
        processRunner.registerProcess(new ObservedProcess(
            8100L, true, Optional.of(Instant.parse("2026-11-20T11:50:00Z")),
            Optional.of("java -jar wiremock.jar"), List.of(), List.of(), Optional.empty(), Optional.of("java")
        ));
        httpClient.stubGet(URI.create("http://127.0.0.1:8080/__admin/health"), 200, "{\"status\":\"healthy\"}");

        Map<String, JsonValue.JsonObject> liveMappings = new LinkedHashMap<>();
        httpClient.stub("GET", URI.create("http://127.0.0.1:8080/__admin/mappings"), _ -> {
            List<JsonValue> arr = new ArrayList<>(liveMappings.values());
            return Result.ok(new HttpResponseData(200, Map.of(), Json.stringify(Json.obj(Map.of("mappings", Json.arr(arr))))));
        });
        httpClient.stub("POST", URI.create("http://127.0.0.1:8080/__admin/mappings/import"), req -> {
            JsonValue.JsonObject payload = (JsonValue.JsonObject) Assert.assertOk(Json.parse(req.body()), "import payload");
            JsonValue.JsonArray arr = (JsonValue.JsonArray) payload.get("mappings").orElseThrow();
            for (JsonValue el : arr.elements()) {
                JsonValue.JsonObject m = (JsonValue.JsonObject) el;
                String id = ((JsonValue.JsonString) m.get("id").orElseThrow()).value();
                liveMappings.put(id, m);
            }
            return Result.ok(new HttpResponseData(200, Map.of(), "{}"));
        });

        StatusShell.EstateStatus drifted = Assert.assertOk(statusShell.status(project), "status with drifted gateway");
        GatewayShell.GatewayStatusReport driftedGw = drifted.gateway().report().orElseThrow();
        Assert.assertEquals(Ownership.MANAGED, driftedGw.discovery().ownership(), "gateway MANAGED");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, driftedGw.discovery().lifecycle(), "gateway RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), driftedGw.discovery().health(), "gateway HEALTHY");
        Assert.assertEquals(Optional.of(8100L), driftedGw.discovery().pid(), "gateway pid");
        Assert.assertEquals(Optional.of(Duration.ofMinutes(10)), driftedGw.uptime(), "gateway uptime");
        Assert.assertEquals(GatewaySyncStatus.DRIFTED, driftedGw.drift().syncStatus(), "gateway DRIFTED");
        Assert.assertEquals(5, driftedGw.drift().drifted().size(), "all 5 services UNSET");

        GatewayShell gatewayShell = new GatewayShell(stateStore, processRunner, portScanner, httpClient, projectFiles, clock, observer);
        Assert.assertOk(gatewayShell.reconcile(project), "reconcile converges");

        StatusShell.EstateStatus synced = Assert.assertOk(statusShell.status(project), "status after reconcile");
        GatewayShell.GatewayStatusReport syncedGw = synced.gateway().report().orElseThrow();
        Assert.assertEquals(GatewaySyncStatus.IN_SYNC, syncedGw.drift().syncStatus(), "gateway IN_SYNC");
        Assert.assertTrue(syncedGw.drift().drifted().isEmpty(), "no drifted services");
        Assert.assertEquals(0, processRunner.spawnedRequests().size(), "status never spawns processes");
        Assert.assertEquals(0, processRunner.stoppedPids().size(), "status never stops processes");
        Assert.assertNotContains(synced.toString(), "top-secret-estate", "EstateStatus never holds secrets");
    }

    public static void testStatusPropagatesGatewayAdminError() {
        Path root = Path.of("C:/work/acme").toAbsolutePath().normalize();
        Project project = loadRichProject(root, "sec");
        var stateStore = new InMemoryStateStore();
        var clock = new FakeClock(Instant.parse("2026-11-20T12:00:00Z"));
        var processRunner = new FakeProcessRunner(clock);
        var portScanner = new FakePortScanner().bind(8080, 9900L);
        processRunner.registerProcess(new ObservedProcess(
            9900L, true, Optional.of(clock.now()), Optional.of("java -jar wiremock.jar"),
            List.of(), List.of(), Optional.empty(), Optional.of("java")
        ));
        var httpClient = new FakeHttpClient()
            .stubGet(URI.create("http://127.0.0.1:8080/__admin/health"), 200, "OK")
            .stubGet(URI.create("http://127.0.0.1:8080/__admin/mappings"), 500, "boom");

        StatusShell statusShell = new StatusShell(stateStore, processRunner, portScanner, httpClient, new FakeProjectFiles(), clock);
        DomainError err = Assert.assertErr(statusShell.status(project), "status propagates gateway admin failure");
        Assert.assertEquals("GATEWAY_ADMIN_ERROR", err.code(), "GATEWAY_ADMIN_ERROR code");
    }

    public static void testStatusReadsManagedRecordsBeforePortScanAndReportsStopping() {
        Path root = Path.of("C:/work/acme").toAbsolutePath().normalize();
        var configSource = new InMemoryConfigSource(root)
            .withFile(root.resolve("procomp.json"), """
                {
                  "project": "acme",
                  "runtimes": {
                    "java": {
                      "command": ["java", "-jar", "svc.jar"],
                      "healthPath": "/actuator/health"
                    }
                  },
                  "services": {
                    "orders": { "runtime": "java", "port": 9001, "workingDir": "orders" }
                  }
                }
                """);
        Project project = Assert.assertOk(new ProjectLoader(configSource).load(Optional.empty()), "project loads");
        var stateStore = new InMemoryStateStore();
        var clock = new FakeClock(Instant.parse("2026-11-20T12:00:00Z"));
        var processRunner = new FakeProcessRunner(clock);
        // Track whether portScanner is invoked for a managed service (it must not be!)
        final int[] portScanCalls = {0};
        procomp.shell.ports.PortScanner trackingScanner = new procomp.shell.ports.PortScanner() {
            @Override
            public boolean isTcpListening(int port, Duration timeout) {
                return false;
            }
            @Override
            public procomp.core.common.Result<Optional<procomp.core.process.PortBinding>, DomainError> findListener(int port) {
                portScanCalls[0]++;
                return procomp.core.common.Result.ok(Optional.of(new procomp.core.process.PortBinding(port, Optional.of(4100L), "127.0.0.1:" + port)));
            }
            @Override
            public procomp.core.common.Result<java.util.Map<Integer, procomp.core.process.PortBinding>, DomainError> findListeners(java.util.Set<Integer> ports) {
                portScanCalls[0]++;
                return procomp.core.common.Result.ok(java.util.Map.of(9001, new procomp.core.process.PortBinding(9001, Optional.of(4100L), "127.0.0.1:9001")));
            }
        };
        var httpClient = new FakeHttpClient(); // health check fails (no stub)

        ManagedProcessRecord.Stopping stopping = new ManagedProcessRecord.Running(
            4100L, clock.now().minusSeconds(60), List.of("java", "-jar", "svc.jar"), Optional.empty(),
            stateStore.logPath("acme", ProcessKey.service("orders"), false),
            stateStore.logPath("acme", ProcessKey.service("orders"), true)
        ).requestStop(clock.now().minusSeconds(2));
        Assert.assertOk(stateStore.writeManagedProcess("acme", ProcessKey.service("orders"), stopping), "seed stopping");
        processRunner.registerProcess(new ObservedProcess(
            4100L, true, Optional.of(clock.now().minusSeconds(60)), Optional.of("java -jar svc.jar"),
            List.of(), List.of(), Optional.empty(), Optional.of("java")
        ));

        StatusShell statusShell = new StatusShell(stateStore, processRunner, trackingScanner, httpClient, new FakeProjectFiles(), clock);
        StatusShell.EstateStatus estate = Assert.assertOk(statusShell.status(project), "status succeeds");
        StatusShell.ServiceStatusRow row = estate.services().get(0);
        Assert.assertEquals(Ownership.MANAGED, row.ownership(), "stopping service is MANAGED, never CONFLICT");
        Assert.assertEquals(ProcessLifecycleState.STOPPING, row.lifecycle(), "stopping service lifecycle is STOPPING");
        Assert.assertEquals(Optional.empty(), row.health(), "stopping service has no health");
        Assert.assertEquals(0, portScanCalls[0], "port scan skipped when all services have managed records");
    }

    public static void testStatusReusesSingleBatchPortSnapshotForUnmanagedGateway() {
        Path root = Path.of("C:/work/acme").toAbsolutePath().normalize();
        Project project = loadRichProject(root, "sec");
        var stateStore = new InMemoryStateStore();
        var clock = new FakeClock(Instant.parse("2026-11-20T12:00:00Z"));
        var processRunner = new FakeProcessRunner(clock);
        var httpClient = new FakeHttpClient();
        var projectFiles = new FakeProjectFiles();

        final int[] batchCalls = {0};
        final int[] singleCalls = {0};
        final java.util.Set<Integer> scannedPorts = new java.util.LinkedHashSet<>();
        procomp.shell.ports.PortScanner trackingScanner = new procomp.shell.ports.PortScanner() {
            @Override
            public boolean isTcpListening(int port, Duration timeout) {
                return port == 8080;
            }
            @Override
            public Result<Optional<procomp.core.process.PortBinding>, DomainError> findListener(int port) {
                singleCalls[0]++;
                return Result.ok(Optional.empty());
            }
            @Override
            public Result<Map<Integer, procomp.core.process.PortBinding>, DomainError> findListeners(java.util.Set<Integer> ports) {
                batchCalls[0]++;
                scannedPorts.addAll(ports);
                if (ports.contains(8080)) {
                    return Result.ok(Map.of(8080, new procomp.core.process.PortBinding(8080, Optional.of(8800L), "127.0.0.1:8080")));
                }
                return Result.ok(Map.of());
            }
        };

        processRunner.registerProcess(new ObservedProcess(
            8800L, true, Optional.of(Instant.parse("2026-11-20T11:00:00Z")),
            Optional.of("java -jar wiremock.jar"), List.of(), List.of(), Optional.empty(), Optional.of("java")
        ));
        httpClient.stubGet(URI.create("http://127.0.0.1:8080/__admin/health"), 200, "OK");
        httpClient.stubGet(URI.create("http://127.0.0.1:8080/__admin/mappings"), 200, "{\"mappings\":[]}");

        StatusShell statusShell = new StatusShell(stateStore, processRunner, trackingScanner, httpClient, projectFiles, clock);
        StatusShell.EstateStatus status = Assert.assertOk(statusShell.status(project), "status succeeds");
        Assert.assertEquals(1, batchCalls[0], "exactly one batch port scan for unmanaged services + unmanaged gateway");
        Assert.assertEquals(0, singleCalls[0], "no duplicate single-port findListener call for gateway");
        Assert.assertTrue(scannedPorts.contains(8080), "gateway port included in batch scan");
        Assert.assertTrue(scannedPorts.contains(9001), "unmanaged service port included in batch scan");
        GatewayShell.GatewayStatusReport gw = status.gateway().report().orElseThrow();
        Assert.assertEquals(Ownership.UNMANAGED, gw.discovery().ownership(), "unmanaged gateway discovered from batch snapshot");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, gw.discovery().lifecycle(), "unmanaged gateway running");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), gw.discovery().health(), "unmanaged gateway healthy");
    }

    public static void testStatusAggregatesRssAcrossManagedUnmanagedConflictAndGatewayInSingleBatch() {
        Path root = Path.of("C:/work/acme").toAbsolutePath().normalize();
        Project project = loadRichProject(root, "sec");
        var stateStore = new InMemoryStateStore();
        var clock = new FakeClock(Instant.parse("2026-11-20T12:00:00Z"));
        var processRunner = new FakeProcessRunner(clock);
        var portScanner = new FakePortScanner();
        var httpClient = new FakeHttpClient();
        var projectFiles = new FakeProjectFiles();

        // Stopped estate -> totalRssBytes is empty
        StatusShell statusShell = new StatusShell(stateStore, processRunner, portScanner, httpClient, projectFiles, clock);
        StatusShell.EstateStatus stopped = Assert.assertOk(statusShell.status(project), "stopped status succeeds");
        Assert.assertEquals(Optional.empty(), stopped.totalRssBytes(), "stopped estate has empty totalRssBytes");

        long mb = 1024L * 1024L;
        // 1. orders: MANAGED (PID 4100, 200 MB via batch snapshot; ObservedProcess rssBytes empty)
        Assert.assertOk(stateStore.writeManagedProcess("acme", ProcessKey.service("orders"), new ManagedProcessRecord.Running(
            4100L, Instant.parse("2026-11-20T11:45:00Z"), List.of("java", "-jar", "orders.jar"),
            Optional.empty(), stateStore.logPath("acme", ProcessKey.service("orders"), false),
            stateStore.logPath("acme", ProcessKey.service("orders"), true)
        )), "seed orders");
        processRunner.registerProcess(new ObservedProcess(
            4100L, true, Optional.of(Instant.parse("2026-11-20T11:45:00Z")),
            Optional.of("java -jar orders.jar"), List.of(), List.of(), Optional.empty(), Optional.of("java")
        ));
        processRunner.setRssBytes(4100L, 200L * mb);
        httpClient.stubGet(URI.create("http://127.0.0.1:9001/actuator/health"), 200, "UP");

        // 2. billing: UNMANAGED (PID 5200, 150 MB)
        portScanner.bind(9002, 5200L);
        processRunner.registerProcess(new ObservedProcess(
            5200L, true, Optional.of(Instant.parse("2026-11-20T11:50:00Z")),
            Optional.of("java -jar billing.jar"), List.of(), List.of(), Optional.empty(), Optional.of("java")
        ));
        processRunner.setRssBytes(5200L, 150L * mb);
        httpClient.stubGet(URI.create("http://127.0.0.1:9002/actuator/health"), 200, "UP");

        // 3. payments: CONFLICT (PID 6300, 40 MB)
        portScanner.bind(9003, 6300L);
        processRunner.registerProcess(new ObservedProcess(
            6300L, true, Optional.of(Instant.parse("2026-11-20T11:30:00Z")),
            Optional.of("python -m http.server 9003"), List.of(), List.of(), Optional.empty(), Optional.of("python")
        ));
        processRunner.setRssBytes(6300L, 40L * mb);

        // 4. gateway: UNMANAGED (PID 8800, 90 MB)
        portScanner.bind(8080, 8800L);
        processRunner.registerProcess(new ObservedProcess(
            8800L, true, Optional.of(Instant.parse("2026-11-20T11:00:00Z")),
            Optional.of("java -jar wiremock.jar"), List.of(), List.of(), Optional.empty(), Optional.of("java")
        ));
        processRunner.setRssBytes(8800L, 90L * mb);
        httpClient.stubGet(URI.create("http://127.0.0.1:8080/__admin/health"), 200, "OK");
        httpClient.stubGet(URI.create("http://127.0.0.1:8080/__admin/mappings"), 200, "{\"mappings\":[]}");

        int callsBefore = processRunner.rssSnapshotCalls();
        StatusShell.EstateStatus running = Assert.assertOk(statusShell.status(project), "running status succeeds");
        Assert.assertEquals(callsBefore + 1, processRunner.rssSnapshotCalls(), "status performs exactly one batch RSS snapshot");

        Map<String, StatusShell.ServiceStatusRow> byName = new LinkedHashMap<>();
        for (StatusShell.ServiceStatusRow row : running.services()) {
            byName.put(row.service(), row);
        }
        Assert.assertEquals(Optional.of(200L * mb), byName.get("orders").rssBytes(), "managed orders RSS");
        Assert.assertEquals(Optional.of(150L * mb), byName.get("billing").rssBytes(), "unmanaged billing RSS");
        Assert.assertEquals(Optional.of(40L * mb), byName.get("payments").rssBytes(), "conflict payments RSS");
        Assert.assertEquals(Optional.empty(), byName.get("shipping").rssBytes(), "stopped shipping RSS empty");
        Assert.assertEquals(Optional.of(90L * mb), running.gateway().report().orElseThrow().rssBytes(), "gateway RSS");
        Assert.assertEquals(Optional.of(480L * mb), running.totalRssBytes(), "total RSS sums all running services + gateway");
    }

    public static void testStatusIgnoresLingeringOsPortBindingWhenPidIsDeadAndPortNotAcceptingConnections() {
        Path root = Path.of("C:/work/lingering-port").toAbsolutePath().normalize();
        Project project = loadRichProject(root, "secret");
        var stateStore = new InMemoryStateStore();
        var clock = new FakeClock(Instant.parse("2026-12-01T10:00:00Z"));
        var processRunner = new FakeProcessRunner(clock);
        var portScanner = new FakePortScanner()
            .bindLingeringDeadListener(9001, 44444L) // dead PID not in processRunner & TCP connect fails
            .bind(9002, 55555L);                     // uninspectable PID, but TCP connect succeeds -> real CONFLICT
        var httpClient = new FakeHttpClient();
        var projectFiles = new FakeProjectFiles();

        StatusShell statusShell = new StatusShell(stateStore, processRunner, portScanner, httpClient, projectFiles, clock);
        StatusShell.EstateStatus status = Assert.assertOk(statusShell.status(project), "status succeeds");

        StatusShell.ServiceStatusRow orders = status.services().stream()
            .filter(r -> r.service().equals("orders")).findFirst().orElseThrow();
        Assert.assertEquals(Ownership.NONE, orders.ownership(), "lingering dead-PID socket ignored -> NONE");
        Assert.assertEquals(ProcessLifecycleState.STOPPED, orders.lifecycle(), "lingering dead-PID socket ignored -> STOPPED");
        Assert.assertEquals(Optional.empty(), orders.health(), "stopped has no health");

        StatusShell.ServiceStatusRow billing = status.services().stream()
            .filter(r -> r.service().equals("billing")).findFirst().orElseThrow();
        Assert.assertEquals(Ownership.CONFLICT, billing.ownership(), "live accepting port still reports CONFLICT");
    }

    public static void testStatusIncludesProcompMemoryPrivateBytesHostMemoryAndGcRunsOnAllLocalJvms() {
        Path root = Path.of("C:/work/acme").toAbsolutePath().normalize();
        Project project = loadRichProject(root, "secret-mem-gc");
        var stateStore = new InMemoryStateStore();
        var clock = new FakeClock(Instant.parse("2026-11-20T12:00:00Z"));
        var processRunner = new FakeProcessRunner(clock);
        var portScanner = new FakePortScanner();
        var httpClient = new FakeHttpClient();
        var projectFiles = new FakeProjectFiles();
        var routingShell = new RoutingShell(stateStore);
        var processShell = new ProcessShell(stateStore, processRunner, portScanner, httpClient, projectFiles, clock, procomp.shell.ports.ProgressObserver.noop());
        var gatewayShell = new GatewayShell(stateStore, processRunner, portScanner, httpClient, projectFiles, clock, procomp.shell.ports.ProgressObserver.noop());
        var statusShell = new StatusShell(routingShell, processShell, gatewayShell, clock);

        long mb = 1024L * 1024L;
        long gb = 1024L * mb;

        // Route orders LOCAL; leave billing/payments/shipping REMOTE
        Assert.assertOk(routingShell.updateRoutes(project, List.of("orders"), Route.LOCAL), "route orders local");

        // orders: MANAGED JVM (PID 4100: 200 MB RSS, 350 MB Private)
        Assert.assertOk(stateStore.writeManagedProcess("acme", ProcessKey.service("orders"), new ManagedProcessRecord.Running(
            4100L, Instant.parse("2026-11-20T11:45:00Z"), List.of("java", "-jar", "orders.jar"),
            Optional.empty(), stateStore.logPath("acme", ProcessKey.service("orders"), false),
            stateStore.logPath("acme", ProcessKey.service("orders"), true)
        )), "seed orders");
        processRunner.registerProcess(new ObservedProcess(
            4100L, true, Optional.of(Instant.parse("2026-11-20T11:45:00Z")),
            Optional.of("java -jar orders.jar"), List.of(), List.of(), Optional.empty(), Optional.of("java")
        ));
        processRunner.setProcessMemory(4100L, 200L * mb, 350L * mb);
        httpClient.stubGet(URI.create("http://127.0.0.1:9001/actuator/health"), 200, "UP");

        // gateway: MANAGED JVM (PID 8800: 90 MB RSS, 160 MB Private)
        portScanner.bind(8080, 8800L);
        processRunner.registerProcess(new ObservedProcess(
            8800L, true, Optional.of(Instant.parse("2026-11-20T11:00:00Z")),
            Optional.of("java -jar wiremock.jar"), List.of(), List.of(), Optional.empty(), Optional.of("java")
        ));
        processRunner.setProcessMemory(8800L, 90L * mb, 160L * mb);
        httpClient.stubGet(URI.create("http://127.0.0.1:8080/__admin/health"), 200, "OK");
        httpClient.stubGet(URI.create("http://127.0.0.1:8080/__admin/mappings"), 200, "{\"mappings\":[]}");

        // procomp itself (PID 9999: 60 MB RSS, 57 MB Private) + HostMemory (16 GB RAM, 6 GB free, 24 GB commit limit, 14 GB committed)
        processRunner.setCurrentPid(9999L);
        processRunner.setProcessMemory(9999L, 60L * mb, 57L * mb);
        processRunner.setHostMemory(new procomp.core.process.HostMemory(
            16L * gb, Optional.of(6L * gb), Optional.of(24L * gb), Optional.of(14L * gb)
        ));

        StatusShell.EstateStatus estate = Assert.assertOk(statusShell.status(project), "status succeeds");
        Assert.assertEquals(Optional.of(350L * mb), estate.totalRssBytes(), "total RSS sums orders + gateway + procomp");
        Assert.assertEquals(Optional.of(567L * mb), estate.totalPrivateBytes(), "total Private sums orders + gateway + procomp");
        Assert.assertEquals(9999L, estate.procompMemory().orElseThrow().pid(), "procompMemory pid");
        Assert.assertEquals(Optional.of(10L * gb), estate.hostMemory().orElseThrow().commitAvailableBytes(), "commit left");

        // Run GC in unselected/LOCAL scope -> targets orders (4100), gateway (8800), and procomp (9999)
        ProcessShell.GcResult gcAll = Assert.assertOk(
            processShell.gc(project, new ProcessShell.GcRequest(List.of())),
            "gc LOCAL succeeds"
        );
        Assert.assertEquals(3, gcAll.ranCount(), "GC ran on orders + gateway + procomp");
        Assert.assertEquals(0, gcAll.failedCount(), "no GC failures");
        Assert.assertTrue(processRunner.gcPids().containsAll(List.of(4100L, 8800L, 9999L)), "all 3 JVM PIDs received GC");
    }

    public static void testStatusSkipsGitObservationWhenIncludeGitFalse() {
        Path root = Path.of("C:/work/acme").toAbsolutePath().normalize();
        var configSource = new InMemoryConfigSource(root)
            .withFile(root.resolve("procomp.json"), """
                {
                  "project": "acme",
                  "repositoriesRoot": ".",
                  "runtimes": {
                    "java": { "command": ["java", "-jar", "svc.jar"] }
                  },
                  "services": {
                    "orders": { "runtime": "java", "port": 9001, "repositoryUrl": "https://example.com/orders.git" },
                    "static-app": { "runtime": "java", "port": 9002, "workingDir": "static-app" }
                  }
                }
                """);
        Project project = Assert.assertOk(new ProjectLoader(configSource).load(Optional.empty()), "project loads");
        var stateStore = new InMemoryStateStore();
        var clock = new FakeClock(Instant.parse("2026-11-20T12:00:00Z"));
        var processRunner = new FakeProcessRunner(clock);
        final int[] observeCalls = {0};
        procomp.shell.ports.GitRepositoryReader trackingGitReader = new procomp.shell.ports.GitRepositoryReader() {
            @Override
            public Result<procomp.core.git.RepositoryObservation, DomainError> observe(procomp.core.project.RepositoryRef repo) {
                observeCalls[0]++;
                return Result.ok(new procomp.core.git.RepositoryObservation.NotCloned(repo));
            }

            @Override
            public Result<List<procomp.core.git.BranchInfo>, DomainError> listBranches(procomp.core.project.RepositoryRef repo) {
                return Result.ok(List.of());
            }

            @Override
            public Result<List<procomp.core.git.StashEntry>, DomainError> listStashes(procomp.core.project.RepositoryRef repo) {
                return Result.ok(List.of());
            }

            @Override
            public Result<Optional<String>, DomainError> resolveDefaultBranch(procomp.core.project.RepositoryRef repo) {
                return Result.ok(Optional.empty());
            }
        };
        GitShell gitShell = new GitShell(stateStore, processRunner, trackingGitReader, clock, new RecordingObserver());
        StatusShell statusShell = new StatusShell(
            stateStore, processRunner, new FakePortScanner(), new FakeHttpClient(),
            new FakeProjectFiles(), clock, new RecordingObserver(), Optional.of(gitShell)
        );

        StatusShell.EstateStatus fast = Assert.assertOk(
            statusShell.status(project, StatusShell.StatusScope.ALL, false),
            "status with includeGit=false succeeds"
        );
        Assert.assertEquals(0, observeCalls[0], "includeGit=false must not invoke GitRepositoryReader.observe");
        StatusShell.ServiceStatusRow ordersRow = fast.services().stream()
            .filter(r -> r.service().equals("orders")).findFirst().orElseThrow();
        StatusShell.ServiceStatusRow staticRow = fast.services().stream()
            .filter(r -> r.service().equals("static-app")).findFirst().orElseThrow();
        Assert.assertEquals(Optional.of("orders"), ordersRow.repository(), "orders reports configured repository name");
        Assert.assertTrue(ordersRow.git().isEmpty(), "orders git observation omitted when includeGit=false");
        Assert.assertTrue(staticRow.repository().isEmpty(), "static-app has no configured repository");
        Assert.assertTrue(staticRow.git().isEmpty(), "static-app git observation empty");

        StatusShell.EstateStatus full = Assert.assertOk(
            statusShell.status(project, StatusShell.StatusScope.ALL, true),
            "status with includeGit=true succeeds"
        );
        Assert.assertEquals(1, observeCalls[0], "includeGit=true observes configured repository");
        StatusShell.ServiceStatusRow ordersFull = full.services().stream()
            .filter(r -> r.service().equals("orders")).findFirst().orElseThrow();
        Assert.assertTrue(ordersFull.git().isPresent(), "orders git observation present when includeGit=true");
    }

    public static void testStatusBatchesPortScanForMultipleOrphanedDeadManagedRecordsWithoutNPlusOneScans() {
        Path root = Path.of("C:/work/acme").toAbsolutePath().normalize();
        Project project = loadRichProject(root, "sec");
        var stateStore = new InMemoryStateStore();
        var clock = new FakeClock(Instant.parse("2026-11-20T12:00:00Z"));
        var processRunner = new FakeProcessRunner(clock);
        var httpClient = new FakeHttpClient();
        var projectFiles = new FakeProjectFiles();

        // Seed dead/orphaned Managed records on orders (9001), billing (9002), payments (9003), and gateway (8080)
        // as would happen after a machine reboot.
        for (String svc : List.of("orders", "billing", "payments")) {
            Assert.assertOk(stateStore.writeManagedProcess("acme", ProcessKey.service(svc), new ManagedProcessRecord.Running(
                4000L + svc.length(), clock.now().minusSeconds(3600), List.of("java", "-jar", svc + ".jar"),
                Optional.empty(), stateStore.logPath("acme", ProcessKey.service(svc), false),
                stateStore.logPath("acme", ProcessKey.service(svc), true)
            )), "seed dead managed record for " + svc);
        }
        Assert.assertOk(stateStore.writeManagedProcess("acme", ProcessKey.gateway(), new ManagedProcessRecord.Running(
            4999L, clock.now().minusSeconds(3600), List.of("java", "-jar", "wiremock.jar"),
            Optional.empty(), stateStore.logPath("acme", ProcessKey.gateway(), false),
            stateStore.logPath("acme", ProcessKey.gateway(), true)
        )), "seed dead managed gateway record");

        // User started orders from IDE on port 9001 (PID 7777); billing & payments remain free
        processRunner.registerProcess(new ObservedProcess(
            7777L, true, Optional.of(clock.now()), Optional.of("java -jar orders.jar"),
            List.of(), List.of(new ParentProcess(2200L, Optional.of("idea64.exe"), Optional.of("idea64.exe"))),
            Optional.empty(), Optional.of("java")
        ));
        httpClient.stubGet(URI.create("http://127.0.0.1:9001/actuator/health"), 200, "UP");

        final int[] batchCalls = {0};
        final int[] singleCalls = {0};
        final java.util.Set<Integer> scannedPorts = new java.util.LinkedHashSet<>();
        procomp.shell.ports.PortScanner trackingScanner = new procomp.shell.ports.PortScanner() {
            @Override
            public boolean isTcpListening(int port, Duration timeout) {
                return port == 9001;
            }
            @Override
            public Result<Optional<procomp.core.process.PortBinding>, DomainError> findListener(int port) {
                singleCalls[0]++;
                return Result.ok(Optional.empty());
            }
            @Override
            public Result<Map<Integer, procomp.core.process.PortBinding>, DomainError> findListeners(java.util.Set<Integer> ports) {
                batchCalls[0]++;
                scannedPorts.addAll(ports);
                if (ports.contains(9001)) {
                    return Result.ok(Map.of(9001, new procomp.core.process.PortBinding(9001, Optional.of(7777L), "127.0.0.1:9001")));
                }
                return Result.ok(Map.of());
            }
        };

        StatusShell statusShell = new StatusShell(stateStore, processRunner, trackingScanner, httpClient, projectFiles, clock);
        StatusShell.EstateStatus estate = Assert.assertOk(statusShell.status(project), "status succeeds");

        Assert.assertEquals(1, batchCalls[0], "single batch port scan covers all orphaned dead managed records");
        Assert.assertEquals(0, singleCalls[0], "zero N+1 single-port findListener calls");
        Assert.assertTrue(scannedPorts.containsAll(List.of(9001, 9002, 9003, 8080)), "all dead managed ports included in batch scan");

        Map<String, StatusShell.ServiceStatusRow> byName = new LinkedHashMap<>();
        for (StatusShell.ServiceStatusRow row : estate.services()) {
            byName.put(row.service(), row);
        }
        Assert.assertEquals(Ownership.UNMANAGED, byName.get("orders").ownership(), "orders IDE listener supersedes dead record");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, byName.get("orders").lifecycle(), "orders IDE is RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), byName.get("orders").health(), "orders IDE is HEALTHY");
        Assert.assertEquals(Ownership.MANAGED, byName.get("billing").ownership(), "billing with free port remains MANAGED");
        Assert.assertEquals(ProcessLifecycleState.CRASHED, byName.get("billing").lifecycle(), "billing with free port remains CRASHED");
        Assert.assertEquals(Optional.empty(), byName.get("billing").health(), "billing crashed has no health");
        Assert.assertEquals(Ownership.MANAGED, estate.gateway().report().orElseThrow().discovery().ownership(), "gateway with free port remains MANAGED");
        Assert.assertEquals(ProcessLifecycleState.CRASHED, estate.gateway().report().orElseThrow().discovery().lifecycle(), "gateway with free port remains CRASHED");
        Assert.assertEquals(Optional.empty(), estate.gateway().report().orElseThrow().discovery().health(), "gateway crashed has no health");
    }

    private static Project loadRichProject(Path root, String secret) {
        var configSource = new InMemoryConfigSource(root)
            .withEnv("ESTATE_SECRET", secret)
            .withFile(root.resolve("procomp.json"), """
                {
                  "project": "acme",
                  "defaults": {
                    "proxyPathTemplate": "/{{service}}",
                    "remoteUrlTemplate": "https://shared-dev.mycorp/{{service}}",
                    "env": {
                      "API_TOKEN": "${env:ESTATE_SECRET}"
                    }
                  },
                  "runtimes": {
                    "java": {
                      "command": ["java", "-Dserver.port={{port}}", "-jar", "{{artifact}}"],
                      "healthPath": "/actuator/health",
                      "artifactGlob": "build/libs/*.jar",
                      "artifactExclude": "*-plain.jar"
                    }
                  },
                  "gateway": {
                    "type": "wiremock",
                    "port": 8080,
                    "healthPath": "/__admin/health"
                  },
                  "services": {
                    "orders": { "runtime": "java", "port": 9001, "workingDir": "orders" },
                    "billing": { "runtime": "java", "port": 9002, "workingDir": "billing" },
                    "payments": { "runtime": "java", "port": 9003, "workingDir": "payments" },
                    "inventory": { "runtime": "java", "port": 9004, "workingDir": "inventory" },
                    "shipping": { "runtime": "java", "port": 9005, "workingDir": "shipping" }
                  }
                }
                """);
        return Assert.assertOk(new ProjectLoader(configSource).load(Optional.empty()), "rich project loads");
    }
}
