package procomp.cli;

import procomp.Assert;
import procomp.core.diagnostics.CommandKind;
import procomp.core.diagnostics.DiagnosticCategory;
import procomp.core.diagnostics.DiagnosticEvent;
import procomp.core.diagnostics.ShellDialect;
import procomp.fakes.FakeClock;
import procomp.fakes.FakeHttpClient;
import procomp.fakes.FakePortScanner;
import procomp.fakes.FakeProcessRunner;
import procomp.fakes.FakeProjectFiles;
import procomp.fakes.InMemoryConfigSource;
import procomp.fakes.InMemoryDiagnosticStore;
import procomp.fakes.InMemoryStateStore;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class DiagCliTest {

    private static final String PROJECT_JSON = """
        {
          "project": "acme-estate",
          "envFiles": [".env"],
          "runtimes": {
            "java": {
              "command": ["java", "-jar", "acme-orders.jar"],
              "healthPath": "/health",
              "env": {
                "SPRING_PROFILES_ACTIVE": "local",
                "API_HEADER": "Bearer ${env:HOST_TOKEN}"
              }
            }
          },
          "services": {
            "orders-svc": {
              "runtime": "java",
              "workingDir": ".",
              "port": 8081,
              "proxyPath": "/orders",
              "remoteUrl": "https://internal.acme.example/orders"
            }
          }
        }
        """;

    public static void testVerboseIsoTimestampsAndAlwaysOnPersistenceAndDiagCommandsAndExport() throws Exception {
        Path configPath = Path.of("/acme/procomp.json").toAbsolutePath().normalize();
        Path envPath = configPath.getParent().resolve(".env");
        Path workingDir = configPath.getParent();

        InMemoryConfigSource configSource = new InMemoryConfigSource(workingDir)
            .withFile(configPath, PROJECT_JSON)
            .withFile(envPath, "DB_PASSWORD=top-secret-db-pass\n")
            .withEnv("HOST_TOKEN", "host-secret-xyz");
        InMemoryStateStore stateStore = new InMemoryStateStore(Path.of("/tmp/procomp-state"));
        InMemoryDiagnosticStore diagStore = new InMemoryDiagnosticStore();
        FakeClock clock = new FakeClock(Instant.parse("2026-11-29T02:54:09.123Z"));
        FakeProcessRunner processRunner = new FakeProcessRunner(clock);
        FakePortScanner portScanner = new FakePortScanner();
        FakeHttpClient httpClient = new FakeHttpClient();
        FakeProjectFiles projectFiles = new FakeProjectFiles().withDirectory(workingDir);

        // 1. Run `procomp -v start orders-svc -d` -> verify ISO-8601 stderr + shell snippet + env masking
        StringWriter out1 = new StringWriter();
        StringWriter err1 = new StringWriter();
        CliRuntime rt1 = CliRuntime.builder(new PrintWriter(out1, true), new PrintWriter(err1, true))
            .configSource(configSource)
            .stateStore(stateStore)
            .diagnosticStore(diagStore)
            .processRunner(processRunner)
            .portScanner(portScanner)
            .httpClient(httpClient)
            .projectFiles(projectFiles)
            .clock(clock)
            .displayZone(ZoneOffset.ofHours(1))
            .defaultShellDialect(ShellDialect.POWERSHELL)
            .build();

        int code1 = Procomp.run(new String[] { "-v", "--config", configPath.toString(), "start", "orders-svc", "-d" }, rt1);
        Assert.assertEquals(0, code1, "start -d should succeed; stderr=" + err1);
        String stderr1 = err1.toString();
        Assert.assertTrue(stderr1.contains("2026-11-29T03:54:09.123+01:00"), "Verbose stderr uses local ISO-8601 timestamp, got:\n" + stderr1);
        Assert.assertFalse(stderr1.contains("[+0."), "Verbose stderr must not use relative [+0.xxx] timestamps");
        Assert.assertTrue(stderr1.contains("$env:SPRING_PROFILES_ACTIVE='local'"), "Shows procomp.json literal env value");
        Assert.assertTrue(stderr1.contains("$env:DB_PASSWORD='<masked:.env>'"), "Masks .env value");
        Assert.assertTrue(stderr1.contains("$env:API_HEADER='<masked:host-env:HOST_TOKEN>'"), "Masks ${env:VAR} value");
        Assert.assertFalse(stderr1.contains("top-secret-db-pass"), "Must never leak .env secret");
        Assert.assertFalse(stderr1.contains("host-secret-xyz"), "Must never leak host secret");

        // Also seed a probe command to verify filtering
        diagStore.append("acme-estate", new DiagnosticEvent.CommandExecuted(
            clock.now(), "run-probe", DiagnosticCategory.DISCOVERY, Optional.empty(),
            CommandKind.PROBE, Optional.empty(), List.of("netstat", "-ano", "-p", "tcp"), Map.of(),
            Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(0), 14L, Optional.empty()
        ));

        // 2. `procomp diag commands --shell bash` hides probes by default
        StringWriter out2 = new StringWriter();
        StringWriter err2 = new StringWriter();
        CliRuntime rt2 = CliRuntime.builder(new PrintWriter(out2, true), new PrintWriter(err2, true))
            .configSource(configSource)
            .stateStore(stateStore)
            .diagnosticStore(diagStore)
            .processRunner(processRunner)
            .portScanner(portScanner)
            .httpClient(httpClient)
            .projectFiles(projectFiles)
            .clock(clock)
            .displayZone(ZoneOffset.UTC)
            .defaultShellDialect(ShellDialect.POWERSHELL)
            .build();
        int code2 = Procomp.run(new String[] { "--config", configPath.toString(), "diag", "commands", "--shell", "bash" }, rt2);
        Assert.assertEquals(0, code2, "diag commands should succeed; stderr=" + err2);
        String cmdsOut = out2.toString();
        Assert.assertTrue(cmdsOut.contains("SPRING_PROFILES_ACTIVE='local'"), "bash translation includes config literal env");
        Assert.assertTrue(cmdsOut.contains("DB_PASSWORD='<masked:.env>'"), "bash translation masks .env");
        Assert.assertFalse(cmdsOut.contains("netstat"), "probe commands hidden by default");

        // 3. `procomp diag commands --all-probes` includes probes
        StringWriter out3 = new StringWriter();
        StringWriter err3 = new StringWriter();
        CliRuntime rt3 = CliRuntime.builder(new PrintWriter(out3, true), new PrintWriter(err3, true))
            .configSource(configSource)
            .stateStore(stateStore)
            .diagnosticStore(diagStore)
            .processRunner(processRunner)
            .portScanner(portScanner)
            .httpClient(httpClient)
            .projectFiles(projectFiles)
            .clock(clock)
            .displayZone(ZoneOffset.UTC)
            .defaultShellDialect(ShellDialect.POWERSHELL)
            .build();
        int code3 = Procomp.run(new String[] { "--config", configPath.toString(), "diag", "commands", "--all-probes" }, rt3);
        Assert.assertEquals(0, code3, "diag commands --all-probes should succeed");
        Assert.assertTrue(out3.toString().contains("netstat"), "probe commands included with --all-probes");

        // 4. `procomp diag export --map-out <file>` anonymizes by default and writes local reverse map
        Path mapFile = Files.createTempFile("procomp-reverse-map", ".json");
        try {
            StringWriter out4 = new StringWriter();
            StringWriter err4 = new StringWriter();
            CliRuntime rt4 = CliRuntime.builder(new PrintWriter(out4, true), new PrintWriter(err4, true))
                .configSource(configSource)
                .stateStore(stateStore)
                .diagnosticStore(diagStore)
                .processRunner(processRunner)
                .portScanner(portScanner)
                .httpClient(httpClient)
                .projectFiles(projectFiles)
                .clock(clock)
                .displayZone(ZoneOffset.UTC)
                .defaultShellDialect(ShellDialect.POWERSHELL)
                .build();
            int code4 = Procomp.run(
                new String[] { "--config", configPath.toString(), "diag", "export", "--map-out", mapFile.toString() },
                rt4
            );
            Assert.assertEquals(0, code4, "diag export should succeed; stderr=" + err4);
            String md = out4.toString();
            Assert.assertTrue(md.contains("# procomp Diagnostic Export (Anonymized)"), "Markdown anonymized header");
            Assert.assertTrue(md.contains("service-01"), "Contains service pseudonym");
            Assert.assertFalse(md.contains("orders-svc"), "Does not leak real service name");
            Assert.assertFalse(md.contains("acme-estate"), "Does not leak real project name");
            Assert.assertFalse(md.contains("top-secret-db-pass"), "Does not leak .env secret");
            Assert.assertTrue(err4.toString().contains("Pseudonymized"), "Prints redaction summary to stderr");

            String mapJson = Files.readString(mapFile, StandardCharsets.UTF_8);
            Assert.assertTrue(mapJson.contains("\"service-01\":\"orders-svc\""), "Reverse map maps service-01 -> orders-svc");
        } finally {
            Files.deleteIfExists(mapFile);
        }
    }
}
