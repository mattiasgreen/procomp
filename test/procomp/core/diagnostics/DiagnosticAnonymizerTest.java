package procomp.core.diagnostics;

import procomp.Assert;
import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.project.Project;
import procomp.core.project.ProjectResolver;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class DiagnosticAnonymizerTest {

    public static void testAnonymizeStripsProprietaryIdentifiersAndPreservesSignal() {
        String configJson = """
            {
              "project": "acme-payments-estate",
              "repositoriesRoot": "C:/Users/jdoe/acme-repos",
              "builders": {
                "acme-maven": { "command": ["mvn", "package"] }
              },
              "runtimes": {
                "acme-spring": {
                  "command": ["java", "-Xmx512m", "-Dacme.tenant=gold", "-jar", "acme-billing-2.4.1.jar"],
                  "healthPath": "/actuator/health"
                }
              },
              "profiles": {
                "checkout-slice": { "local": ["billing-ledger"] }
              },
              "services": {
                "billing-ledger": {
                  "repository": "billing-repo",
                  "runtime": "acme-spring",
                  "builder": "acme-maven",
                  "port": 8081,
                  "proxyPath": "/acme-billing",
                  "remoteUrl": "https://internal.acme-corp.example/api/billing"
                }
              }
            }
            """;

        Path configPath = Path.of("C:/Users/jdoe/acme-config/procomp.json");
        Result<Project, DomainError> res = ProjectResolver.resolve(
            configPath,
            configJson,
            _ -> Result.ok(Optional.empty()),
            Map.of()
        );
        Assert.assertTrue(res.isOk(), "Expected resolve ok, got: " + res);
        Project project = ((Result.Ok<Project, DomainError>) res).value();

        Instant ts = Instant.parse("2026-11-29T02:54:09.123Z");
        Map<String, String> env = new LinkedHashMap<>();
        env.put("SPRING_PROFILES_ACTIVE", "acme-local");
        env.put("ACME_INTERNAL_TENANT", "secret-tenant-42");
        env.put("DB_PASSWORD", "<masked:.env>");

        List<DiagnosticEvent> events = List.of(
            new DiagnosticEvent.CommandExecuted(
                ts, "run-1", DiagnosticCategory.PROCESS, Optional.of("billing-ledger"),
                CommandKind.WORKLOAD, Optional.of("C:\\Users\\jdoe\\acme-repos\\billing-repo"),
                List.of("C:\\Program Files\\Java\\bin\\java.exe", "-Xmx512m", "-Dacme.tenant=gold", "-jar", "acme.billing-2.4.1.jar"),
                env,
                Optional.of("C:\\Users\\jdoe\\AppData\\Local\\procomp\\acme-payments-estate\\billing-ledger.out.log"),
                Optional.empty(),
                Optional.of(9999L), Optional.empty(), 15L,
                Optional.of("Failed connecting to https://internal.acme-corp.example/api/billing with Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjMifQ.sig123456 for jdoe@acme-corp.example")
            ),
            new DiagnosticEvent.HttpExchange(
                ts, "run-1", DiagnosticCategory.DISCOVERY, Optional.of("billing-ledger"),
                "GET", "http://127.0.0.1:8081/actuator/health", Optional.of(503), 120L, Optional.empty()
            )
        );

        DiagnosticAnonymizer.HostMetadata host = new DiagnosticAnonymizer.HostMetadata(
            "Windows 11", "amd64", "25",
            "C:\\Users\\jdoe",
            "C:\\Users\\jdoe\\AppData\\Local\\procomp\\acme-payments-estate",
            "jdoe"
        );
        DiagnosticAnonymizer.ProjectSnapshot snapshot = new DiagnosticAnonymizer.ProjectSnapshot(
            Map.of("billing-ledger", "LOCAL"),
            List.of(new DiagnosticAnonymizer.ServiceSnapshotRow(
                "billing-ledger", "LOCAL", "Managed", "STARTING", "SUCCEEDED", Optional.of(8081)
            )),
            Optional.of("Gateway HEALTHY on 9090")
        );

        DiagnosticAnonymizer.ExportBundle bundle = DiagnosticAnonymizer.export(new DiagnosticAnonymizer.ExportInput(
            project, host, events, Optional.of(snapshot), DiagnosticAnonymizer.ExportFormat.MARKDOWN, true
        ));

        String md = bundle.content();
        List<String> forbidden = List.of(
            "acme-payments-estate", "billing-ledger", "billing-repo", "acme-repos",
            "jdoe", "internal.acme-corp.example", "acme.billing-2.4.1.jar", "2.4.1",
            "ACME_INTERNAL_TENANT", "secret-tenant-42", "acme-local", "gold",
            "eyJhbGciOiJIUzI1NiJ9", "jdoe@acme-corp.example"
        );
        for (String leak : forbidden) {
            Assert.assertFalse(md.contains(leak), "Anonymized export must not contain '" + leak + "', got:\n" + md);
        }

        // Diagnostic signal preserved
        Assert.assertTrue(md.contains("project-01"), "Preserves project pseudonym");
        Assert.assertTrue(md.contains("service-01"), "Preserves consistent service pseudonym");
        Assert.assertTrue(md.contains("java.exe"), "Preserves well-known tool executable");
        Assert.assertTrue(md.contains("-Xmx512m"), "Preserves safe JVM memory flag");
        Assert.assertTrue(md.contains("SPRING_PROFILES_ACTIVE"), "Preserves standard env key");
        Assert.assertTrue(md.contains("ENV_01"), "Pseudonymizes proprietary env key");
        Assert.assertTrue(md.contains("127.0.0.1:8081"), "Preserves loopback + local port");
        Assert.assertTrue(md.contains("503"), "Preserves HTTP status");
        Assert.assertTrue(md.contains("host-01.example.invalid"), "Pseudonymizes remote host");
        Assert.assertEquals("billing-ledger", bundle.reverseMap().get("service-01"), "Reverse map maps pseudonym to real service");
        Assert.assertTrue(bundle.summary().services() == 1 && bundle.summary().envValues() == 3, "Summary counts populated");
    }
}
