package procomp.core.diagnostics;

import procomp.Assert;
import procomp.core.common.DomainError;
import procomp.core.common.Result;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class DiagnosticCodecAndFormatterTest {

    public static void testJsonLineRoundTripAllVariants() {
        Instant ts = Instant.parse("2026-11-29T02:54:09.123Z");
        Map<String, String> env = new LinkedHashMap<>();
        env.put("SPRING_PROFILES_ACTIVE", "local");
        env.put("DB_PASSWORD", "<masked:.env>");

        List<DiagnosticEvent> events = List.of(
            new DiagnosticEvent.SessionStarted(
                ts, "run-1", DiagnosticCategory.SESSION, Optional.empty(),
                "cli", "procomp start orders", "Windows 11", "amd64", "25"
            ),
            new DiagnosticEvent.CommandExecuted(
                ts, "run-1", DiagnosticCategory.PROCESS, Optional.of("orders"),
                CommandKind.WORKLOAD, Optional.of("C:\\repos\\orders"),
                List.of("java", "-jar", "orders.jar"), env,
                Optional.of("C:\\state\\orders.out.log"), Optional.of("C:\\state\\orders.err.log"),
                Optional.of(12345L), Optional.empty(), 15L, Optional.empty()
            ),
            new DiagnosticEvent.HttpExchange(
                ts, "run-1", DiagnosticCategory.GATEWAY, Optional.of("gateway"),
                "GET", "http://127.0.0.1:9090/__admin/mappings", Optional.of(200), 42L, Optional.empty()
            ),
            new DiagnosticEvent.DiagnosticMessage(
                ts, "run-1", DiagnosticCategory.CONFIG, Optional.empty(),
                "Loaded procomp.json", Map.of("services", "3")
            ),
            new DiagnosticEvent.SessionFinished(
                ts, "run-1", DiagnosticCategory.SESSION, Optional.empty(),
                "cli", "procomp start orders", 0, 210L, Optional.empty()
            )
        );

        for (DiagnosticEvent original : events) {
            String line = DiagnosticCodec.toJsonLine(original);
            Assert.assertFalse(line.contains("\n"), "NDJSON line must be single-line");
            Result<DiagnosticEvent, DomainError> parsedRes = DiagnosticCodec.fromJsonLine(line);
            Assert.assertTrue(parsedRes.isOk(), "Expected round-trip ok for " + original + ", got: " + parsedRes);
            DiagnosticEvent decoded = ((Result.Ok<DiagnosticEvent, DomainError>) parsedRes).value();
            Assert.assertEquals(original, decoded, "Round-trip equality");
        }
    }

    public static void testShellCommandFormattingAndLocalIsoTimestamp() {
        Instant ts = Instant.parse("2026-11-29T02:54:09.123456Z");
        String localTs = ShellCommandFormatter.formatLocalTimestamp(ts, ZoneOffset.ofHours(1));
        Assert.assertEquals("2026-11-29T03:54:09.123+01:00", localTs, "Local offset ISO-8601 with millis");

        Map<String, String> env = new LinkedHashMap<>();
        env.put("APP_NAME", "Bob's Orders");
        env.put("DB_PASSWORD", "<masked:.env>");
        DiagnosticEvent.CommandExecuted cmd = new DiagnosticEvent.CommandExecuted(
            ts, "run-1", DiagnosticCategory.PROCESS, Optional.of("orders"),
            CommandKind.WORKLOAD, Optional.of("C:\\my repos\\orders"),
            List.of("java", "-Dmsg=it's ok", "-jar", "orders.jar"), env,
            Optional.of("C:\\state\\orders.out.log"), Optional.of("C:\\state\\orders.err.log"),
            Optional.of(4242L), Optional.empty(), 12L, Optional.empty()
        );

        String ps = ShellCommandFormatter.formatCommand(cmd, ShellDialect.POWERSHELL);
        Assert.assertEquals(
            "Push-Location 'C:\\my repos\\orders'; try { $env:APP_NAME='Bob''s Orders'; $env:DB_PASSWORD='<masked:.env>'; & 'java' '-Dmsg=it''s ok' '-jar' 'orders.jar' } finally { Pop-Location }",
            ps,
            "PowerShell translation"
        );
        Assert.assertFalse(ps.contains("orders.out.log"), "Shell snippet omits stdout redirect");

        String bash = ShellCommandFormatter.formatCommand(cmd, ShellDialect.BASH);
        Assert.assertEquals(
            "(cd 'C:\\my repos\\orders' && APP_NAME='Bob'\\''s Orders' DB_PASSWORD='<masked:.env>' 'java' '-Dmsg=it'\\''s ok' '-jar' 'orders.jar')",
            bash,
            "Bash translation"
        );

        String verboseWorkload = ShellCommandFormatter.formatEventLine(cmd, ZoneOffset.ofHours(1), ShellDialect.POWERSHELL);
        Assert.assertTrue(verboseWorkload.startsWith("2026-11-29T03:54:09.123+01:00 [process] orders: [cmd] Push-Location"), "Verbose workload line");
        Assert.assertTrue(verboseWorkload.contains("stdout=C:\\state\\orders.out.log"), "Verbose line lists log paths separately");

        DiagnosticEvent.CommandExecuted probe = new DiagnosticEvent.CommandExecuted(
            ts, "run-1", DiagnosticCategory.DISCOVERY, Optional.empty(),
            CommandKind.PROBE, Optional.empty(),
            List.of("netstat", "-ano", "-p", "tcp"), Map.of(),
            Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(0), 28L, Optional.empty()
        );
        String verboseProbe = ShellCommandFormatter.formatEventLine(probe, ZoneOffset.ofHours(1), ShellDialect.POWERSHELL);
        Assert.assertEquals(
            "2026-11-29T03:54:09.123+01:00 [discovery] [probe] netstat -ano -p tcp exit=0 (28ms)",
            verboseProbe,
            "Verbose probe compact one-liner"
        );
    }
}
