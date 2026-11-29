package procomp.web;

import procomp.Assert;
import procomp.core.common.Json;
import procomp.core.common.Result;
import procomp.core.diagnostics.CommandKind;
import procomp.core.diagnostics.DiagnosticCategory;
import procomp.core.diagnostics.DiagnosticEvent;
import procomp.fakes.FakeClock;
import procomp.fakes.FakeHttpClient;
import procomp.fakes.FakePortScanner;
import procomp.fakes.FakeProcessRunner;
import procomp.fakes.FakeProjectFiles;
import procomp.fakes.InMemoryConfigSource;
import procomp.fakes.InMemoryDiagnosticStore;
import procomp.fakes.InMemoryStateStore;
import procomp.shell.ProcompRuntime;
import procomp.shell.ProjectLoader;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class DiagnosticsApiTest {

    public static void testGetDiagnosticsFiltersCommandsAndProbesAndIncludesShellSnippets() {
        Path configPath = Path.of("/webtest/procomp.json").toAbsolutePath().normalize();
        Path workingDir = configPath.getParent();
        String jsonCfg = """
            {
              "project": "web-diag-demo",
              "runtimes": {
                "java": { "command": ["java", "-jar", "app.jar"] }
              },
              "services": {
                "orders": { "runtime": "java", "workingDir": ".", "port": 8081 }
              }
            }
            """;

        FakeClock clock = new FakeClock(Instant.parse("2026-11-29T03:00:00Z"));
        InMemoryConfigSource configSource = new InMemoryConfigSource(workingDir).withFile(configPath, jsonCfg);
        InMemoryStateStore stateStore = new InMemoryStateStore(Path.of("/tmp/web-diag-state"));
        InMemoryDiagnosticStore diagStore = new InMemoryDiagnosticStore();

        diagStore.append("web-diag-demo", new DiagnosticEvent.CommandExecuted(
            clock.now(), "r1", DiagnosticCategory.PROCESS, Optional.of("orders"),
            CommandKind.WORKLOAD, Optional.of("/repos/orders"),
            List.of("java", "-jar", "orders.jar"), Map.of("MODE", "local", "SECRET", "<masked:.env>"),
            Optional.of("/logs/orders.out.log"), Optional.empty(), Optional.of(1001L), Optional.empty(), 10L, Optional.empty()
        ));
        diagStore.append("web-diag-demo", new DiagnosticEvent.CommandExecuted(
            clock.now().plusSeconds(1), "r1", DiagnosticCategory.DISCOVERY, Optional.empty(),
            CommandKind.PROBE, Optional.empty(),
            List.of("netstat", "-ano", "-p", "tcp"), Map.of(),
            Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(0), 12L, Optional.empty()
        ));
        diagStore.append("web-diag-demo", new DiagnosticEvent.DiagnosticMessage(
            clock.now().plusSeconds(2), "r1", DiagnosticCategory.GATEWAY, Optional.of("gateway"),
            "Reconciled mappings", Map.of()
        ));

        ProcompRuntime runtime = ProcompRuntime.builder()
            .configSource(configSource)
            .stateStore(stateStore)
            .diagnosticStore(diagStore)
            .processRunner(new FakeProcessRunner(clock))
            .portScanner(new FakePortScanner())
            .httpClient(new FakeHttpClient())
            .projectFiles(new FakeProjectFiles().withDirectory(workingDir))
            .clock(clock)
            .build();
        ProjectLoader loader = ((Result.Ok<ProjectLoader, ?>) runtime.projectLoader()).value();
        LiveProjectHolder holder = new LiveProjectHolder(loader, Optional.of(configPath));
        ApiRouter router = new ApiRouter(runtime, holder, 9090);

        // 1. kind=commands defaults to hiding probes and includes powershell/bash/raw snippets
        ApiRouter.ApiResponse cmdResp = router.handle(new ApiRouter.ApiRequest(
            "GET", "/api/diagnostics", "kind=commands", Map.of("host", "127.0.0.1:9090"), ""
        ));
        Assert.assertEquals(200, cmdResp.statusCode(), "GET /api/diagnostics?kind=commands should return 200");
        Assert.assertTrue(cmdResp.body().contains("Push-Location"), "Includes PowerShell translation");
        Assert.assertTrue(cmdResp.body().contains("MODE='local'"), "Includes Bash translation");
        Assert.assertFalse(cmdResp.body().contains("netstat"), "Hides probe commands by default");

        // 2. kind=commands&includeProbes=true includes probes
        ApiRouter.ApiResponse withProbes = router.handle(new ApiRouter.ApiRequest(
            "GET", "/api/diagnostics", "kind=commands&includeProbes=true", Map.of("host", "127.0.0.1:9090"), ""
        ));
        Assert.assertEquals(200, withProbes.statusCode(), "includeProbes=true should return 200");
        Assert.assertTrue(withProbes.body().contains("netstat"), "Includes probe commands when requested");

        // 3. kind=all&category=gateway filters by category
        ApiRouter.ApiResponse gwOnly = router.handle(new ApiRouter.ApiRequest(
            "GET", "/api/diagnostics", "kind=all&category=gateway", Map.of("host", "127.0.0.1:9090"), ""
        ));
        Assert.assertEquals(200, gwOnly.statusCode(), "category=gateway should return 200");
        Assert.assertTrue(gwOnly.body().contains("Reconciled mappings"), "Includes matching category event");
        Assert.assertFalse(gwOnly.body().contains("orders.jar"), "Excludes non-matching category event");

        // Verify valid JSON envelope
        Assert.assertTrue(Json.parse(gwOnly.body()).isOk(), "Response must be valid JSON");
    }
}
