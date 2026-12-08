package procomp.core.process;

import procomp.Assert;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public final class DiscoveryEngineTest {

    private static final Instant T0 = Instant.parse("2026-11-20T10:00:00Z");
    private static final Instant T1 = Instant.parse("2026-11-20T10:05:00Z");
    private static final Instant T2 = Instant.parse("2026-11-20T10:10:00Z");

    public static void testManagedAliveEvaluatesHealthWithoutAssumingStartingAndDetectsStale() {
        ProcessTarget target = new ProcessTarget(
            "orders",
            Optional.of(9001),
            Optional.of("/actuator/health"),
            Path.of("/state/acme/logs/orders.out.log"),
            Path.of("/state/acme/logs/orders.err.log")
        );
        ManagedProcessRecord record = new ManagedProcessRecord.Running(
            4201L,
            T1,
            List.of("java", "-jar", "orders.jar"),
            Optional.of(T0),
            target.stdoutLog(),
            target.stderrLog()
        );
        ObservedProcess aliveProc = new ObservedProcess(
            4201L,
            true,
            Optional.of(T1),
            Optional.of("java -jar orders.jar"),
            List.of("-jar", "orders.jar"),
            List.of(),
            Optional.of(256L * 1024 * 1024),
            Optional.of("java")
        );

        // Even right after start, HTTP 200 yields RUNNING + HEALTHY
        DiscoveryResult healthyFresh = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.ManagedAlive(record, aliveProc, new HealthCheck.HttpResult(200, "OK"), Optional.of(T0)),
            T2
        ));
        Assert.assertEquals("orders", healthyFresh.target(), "target name");
        Assert.assertEquals(Ownership.MANAGED, healthyFresh.ownership(), "MANAGED ownership");
        Assert.assertEquals(Optional.of("procomp"), healthyFresh.provenance(), "procomp provenance");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, healthyFresh.lifecycle(), "alive process is RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), healthyFresh.health(), "HTTP 200 yields HEALTHY");
        Assert.assertEquals(Optional.of(4201L), healthyFresh.pid(), "managed pid");
        Assert.assertFalse(healthyFresh.stale(), "same artifact timestamp is not stale");
        Assert.assertEquals(Optional.of(Duration.ofMinutes(5)), healthyFresh.uptime(T2), "uptime computed from startTime");

        // HTTP 503 while alive yields RUNNING + UNHEALTHY, and newer artifact timestamp yields stale=true
        DiscoveryResult unhealthyStale = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.ManagedAlive(
                record,
                aliveProc,
                new HealthCheck.HttpResult(503, "Service Unavailable"),
                Optional.of(T2)
            ),
            T2
        ));
        Assert.assertEquals(Ownership.MANAGED, unhealthyStale.ownership(), "still MANAGED");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, unhealthyStale.lifecycle(), "HTTP 503 while alive is RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.UNHEALTHY), unhealthyStale.health(), "HTTP 503 yields UNHEALTHY");
        Assert.assertTrue(unhealthyStale.stale(), "newer artifact timestamp marks process stale");
    }

    public static void testManagedDeadYieldsCrashedWithoutUptimeOrStale() {
        ProcessTarget target = new ProcessTarget(
            "orders",
            Optional.of(9001),
            Optional.of("/actuator/health"),
            Path.of("/state/acme/logs/orders.out.log"),
            Path.of("/state/acme/logs/orders.err.log")
        );
        ManagedProcessRecord record = new ManagedProcessRecord.Running(
            4201L,
            T1,
            List.of("java", "-jar", "orders.jar"),
            Optional.of(T0),
            target.stdoutLog(),
            target.stderrLog()
        );

        // Dead recorded Managed PID with no live port listener -> CRASHED (no uptime, never stale)
        DiscoveryResult crashed = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.ManagedDead(record),
            T2
        ));
        Assert.assertEquals(Ownership.MANAGED, crashed.ownership(), "recorded managed process keeps MANAGED ownership");
        Assert.assertEquals(Optional.of("procomp"), crashed.provenance(), "procomp provenance");
        Assert.assertEquals(ProcessLifecycleState.CRASHED, crashed.lifecycle(), "dead managed process is CRASHED");
        Assert.assertEquals(Optional.empty(), crashed.health(), "crashed process has no health");
        Assert.assertEquals(Optional.of(4201L), crashed.pid(), "retains crashed pid");
        Assert.assertFalse(crashed.stale(), "crashed process is never marked stale");
        Assert.assertEquals(Optional.empty(), crashed.uptime(T2), "crashed process has no uptime");
    }

    public static void testManagedStoppingWithinWindowPastWindowAndWhenDead() {
        ProcessTarget target = new ProcessTarget(
            "orders",
            Optional.of(9001),
            Optional.of("/actuator/health"),
            Path.of("/state/acme/logs/orders.out.log"),
            Path.of("/state/acme/logs/orders.err.log")
        );
        ManagedProcessRecord.Running running = new ManagedProcessRecord.Running(
            4201L,
            T0,
            List.of("java", "-jar", "orders.jar"),
            Optional.of(T0),
            target.stdoutLog(),
            target.stderrLog()
        );
        ManagedProcessRecord.Stopping stopping = running.requestStop(T1);
        Assert.assertEquals(running, stopping.abortStop(), "abortStop restores Running record");

        ObservedProcess aliveProc = new ObservedProcess(
            4201L,
            true,
            Optional.of(T0),
            Optional.of("java -jar orders.jar"),
            List.of("-jar", "orders.jar"),
            List.of(),
            Optional.empty(),
            Optional.of("java")
        );

        // 1. Alive within 15s termination window -> MANAGED / STOPPING (even when health check fails)
        DiscoveryResult midStop = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.ManagedAlive(
                stopping,
                aliveProc,
                new HealthCheck.HttpFailure("Connection refused"),
                Optional.of(T2)
            ),
            T1.plusSeconds(5)
        ));
        Assert.assertEquals(Ownership.MANAGED, midStop.ownership(), "stopping process is MANAGED");
        Assert.assertEquals(ProcessLifecycleState.STOPPING, midStop.lifecycle(), "within window is STOPPING");
        Assert.assertEquals(Optional.empty(), midStop.health(), "stopping process has no health");
        Assert.assertTrue(midStop.state() instanceof ProcessState.Managed.Stopping, "sealed state is Managed.Stopping");
        Assert.assertEquals(Optional.of(4201L), midStop.pid(), "stopping keeps PID");
        Assert.assertFalse(midStop.stale(), "stopping process is not marked stale");
        Assert.assertEquals(Optional.of(Duration.ofSeconds(305)), midStop.uptime(T1.plusSeconds(5)), "stopping retains uptime");

        // 2. Alive past termination window -> self-heals back to normal RUNNING (HEALTHY/UNHEALTHY)
        DiscoveryResult expiredHealthy = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.ManagedAlive(
                stopping,
                aliveProc,
                new HealthCheck.HttpResult(200, "OK"),
                Optional.of(T0)
            ),
            T1.plus(DiscoveryEngine.DEFAULT_TERMINATION_WINDOW)
        ));
        Assert.assertEquals(Ownership.MANAGED, expiredHealthy.ownership(), "expired stopping remains MANAGED");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, expiredHealthy.lifecycle(), "expired stopping falls back to RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), expiredHealthy.health(), "expired stopping falls back to HEALTHY");
        Assert.assertTrue(expiredHealthy.state() instanceof ProcessState.Managed.Running, "sealed state is Managed.Running");

        // 3. Dead with Stopping record -> NONE / STOPPED (not CRASHED!)
        DiscoveryResult exitedCleanly = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.ManagedDead(stopping),
            T1.plusSeconds(2)
        ));
        Assert.assertEquals(Ownership.NONE, exitedCleanly.ownership(), "dead stopping process is NONE");
        Assert.assertEquals(ProcessLifecycleState.STOPPED, exitedCleanly.lifecycle(), "dead stopping process is STOPPED, not CRASHED");
        Assert.assertEquals(Optional.empty(), exitedCleanly.health(), "stopped process has no health");
        Assert.assertTrue(exitedCleanly.state() instanceof ProcessState.Stopped, "sealed state is Stopped");
        Assert.assertEquals(Optional.empty(), exitedCleanly.pid(), "stopped has no pid");
    }

    public static void testPortListenerClassifiesUnmanagedIdeShellAndConflict() {
        ProcessTarget target = new ProcessTarget(
            "billing",
            Optional.of(9002),
            Optional.of("/actuator/health"),
            Path.of("/state/acme/logs/billing.out.log"),
            Path.of("/state/acme/logs/billing.err.log")
        );
        PortBinding listener = new PortBinding(9002, Optional.of(5510L), "127.0.0.1:9002");

        ObservedProcess ideProcess = new ObservedProcess(
            5510L,
            true,
            Optional.of(T1),
            Optional.of("java -agentlib:jdwp -jar billing.jar"),
            List.of("-agentlib:jdwp", "-jar", "billing.jar"),
            List.of(
                new ParentProcess(2200L, Optional.of("\"C:\\Program Files\\JetBrains\\IntelliJ IDEA\\bin\\idea64.exe\""), Optional.of("C:\\Program Files\\JetBrains\\IntelliJ IDEA\\bin\\idea64.exe")),
                new ParentProcess(1000L, Optional.empty(), Optional.of("C:\\Windows\\explorer.exe"))
            ),
            Optional.empty(),
            Optional.of("java")
        );

        // 1. IDE ancestor + failing health -> UNMANAGED ("IDE"), RUNNING + UNHEALTHY (NOT Conflict!)
        DiscoveryResult ideBooting = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.PortOccupied(listener, Optional.of(ideProcess), new HealthCheck.HttpFailure("Connection refused")),
            T2
        ));
        Assert.assertEquals(Ownership.UNMANAGED, ideBooting.ownership(), "booting IDE child is UNMANAGED");
        Assert.assertEquals(Optional.of("IDE"), ideBooting.provenance(), "IDE provenance");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, ideBooting.lifecycle(), "IDE process is RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.UNHEALTHY), ideBooting.health(), "unhealthy IDE is UNHEALTHY");
        Assert.assertEquals(Optional.of(5510L), ideBooting.pid(), "listener pid");
        Assert.assertFalse(ideBooting.stale(), "unmanaged process is never stale");

        // 2. IDE ancestor + passing health -> UNMANAGED ("IDE"), RUNNING + HEALTHY
        DiscoveryResult ideHealthy = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.PortOccupied(listener, Optional.of(ideProcess), new HealthCheck.HttpResult(200, "OK")),
            T2
        ));
        Assert.assertEquals(Ownership.UNMANAGED, ideHealthy.ownership(), "healthy IDE child is UNMANAGED");
        Assert.assertEquals(Optional.of("IDE"), ideHealthy.provenance(), "IDE provenance");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, ideHealthy.lifecycle(), "healthy IDE is RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), ideHealthy.health(), "healthy IDE is HEALTHY");

        // 3. VS Code Insiders / Cursor / macOS path variations recognized as IDE
        ObservedProcess vscodeInsiders = new ObservedProcess(
            5511L,
            true,
            Optional.of(T1),
            Optional.of("node server.js"),
            List.of("server.js"),
            List.of(new ParentProcess(2300L, Optional.of("\"C:\\Users\\dev\\Programs\\Code - Insiders.exe\" --ms-enable"), Optional.empty())),
            Optional.empty(),
            Optional.of("node")
        );
        DiscoveryResult vsCodeBooting = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.PortOccupied(
                new PortBinding(9002, Optional.of(5511L), "127.0.0.1:9002"),
                Optional.of(vscodeInsiders),
                new HealthCheck.HttpResult(503, "Unavailable")
            ),
            T2
        ));
        Assert.assertEquals(Ownership.UNMANAGED, vsCodeBooting.ownership(), "VS Code Insiders ancestor is UNMANAGED");
        Assert.assertEquals(Optional.of("IDE"), vsCodeBooting.provenance(), "VS Code Insiders provenance");

        // 4. Shell-started healthy process -> UNMANAGED ("shell"), HEALTHY (and folder named 'code' is NOT IDE!)
        ObservedProcess shellProcess = new ObservedProcess(
            5512L,
            true,
            Optional.of(T1),
            Optional.of("C:\\code\\billing\\python.exe -m http.server 9002"),
            List.of("-m", "http.server", "9002"),
            List.of(new ParentProcess(2400L, Optional.of("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"), Optional.of("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"))),
            Optional.empty(),
            Optional.of("C:\\code\\billing\\python.exe")
        );
        DiscoveryResult shellHealthy = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.PortOccupied(
                new PortBinding(9002, Optional.of(5512L), "127.0.0.1:9002"),
                Optional.of(shellProcess),
                new HealthCheck.HttpResult(204, "No Content")
            ),
            T2
        ));
        Assert.assertEquals(Ownership.UNMANAGED, shellHealthy.ownership(), "healthy shell listener is UNMANAGED");
        Assert.assertEquals(Optional.of("shell"), shellHealthy.provenance(), "folder named 'code' must not match IDE");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, shellHealthy.lifecycle(), "healthy shell listener is RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), shellHealthy.health(), "204 is 2xx -> HEALTHY");

        // 5. Non-IDE listener failing health -> CONFLICT, RUNNING + UNHEALTHY
        DiscoveryResult conflict = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.PortOccupied(
                new PortBinding(9002, Optional.of(5512L), "127.0.0.1:9002"),
                Optional.of(shellProcess),
                new HealthCheck.HttpResult(404, "Not Found")
            ),
            T2
        ));
        Assert.assertEquals(Ownership.CONFLICT, conflict.ownership(), "non-IDE listener failing health is CONFLICT");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, conflict.lifecycle(), "CONFLICT lifecycle is RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.UNHEALTHY), conflict.health(), "CONFLICT health is UNHEALTHY");
        Assert.assertEquals(Optional.of(5512L), conflict.pid(), "CONFLICT pid retained");

        // 6. No managed record and no listener -> NONE, STOPPED
        DiscoveryResult stopped = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            DiscoveryEvidence.PortFree.INSTANCE,
            T2
        ));
        Assert.assertEquals(Ownership.NONE, stopped.ownership(), "no process -> NONE");
        Assert.assertEquals(Optional.empty(), stopped.provenance(), "NONE has empty provenance");
        Assert.assertEquals(ProcessLifecycleState.STOPPED, stopped.lifecycle(), "no process -> STOPPED");
        Assert.assertEquals(Optional.empty(), stopped.health(), "stopped has no health");
        Assert.assertEquals(Optional.empty(), stopped.pid(), "NONE has empty pid");
    }

    public static void testHealthEvaluationSupportsHttpTcpAndProcessAliveVariants() {
        // Port only (no healthPath) -> TCP listening determines HEALTHY vs STARTING
        ProcessTarget tcpOnly = new ProcessTarget(
            "redis-mock",
            Optional.of(6379),
            Optional.empty(),
            Path.of("/state/acme/logs/redis.out.log"),
            Path.of("/state/acme/logs/redis.err.log")
        );
        ManagedProcessRecord tcpRec = new ManagedProcessRecord.Running(6001L, T0, List.of("redis-server"), Optional.empty(), tcpOnly.stdoutLog(), tcpOnly.stderrLog());
        ObservedProcess tcpProc = new ObservedProcess(6001L, true, Optional.of(T0), Optional.of("redis-server"), List.of(), List.of(), Optional.empty(), Optional.of("redis-server"));

        DiscoveryResult tcpListening = DiscoveryEngine.discover(new DiscoveryInput(
            tcpOnly,
            new DiscoveryEvidence.ManagedAlive(tcpRec, tcpProc, new HealthCheck.TcpResult(true), Optional.empty()),
            T1
        ));
        Assert.assertEquals(ProcessLifecycleState.RUNNING, tcpListening.lifecycle(), "port-only target is RUNNING when TCP listening");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), tcpListening.health(), "port-only target is HEALTHY when TCP listening");

        DiscoveryResult tcpNotYet = DiscoveryEngine.discover(new DiscoveryInput(
            tcpOnly,
            new DiscoveryEvidence.ManagedAlive(tcpRec, tcpProc, new HealthCheck.TcpResult(false), Optional.empty()),
            T1
        ));
        Assert.assertEquals(ProcessLifecycleState.RUNNING, tcpNotYet.lifecycle(), "port-only target is RUNNING when TCP not listening");
        Assert.assertEquals(Optional.of(HealthStatus.UNHEALTHY), tcpNotYet.health(), "port-only target is UNHEALTHY when TCP not listening");

        // Neither port nor healthPath -> process alive determines HEALTHY
        ProcessTarget workerOnly = new ProcessTarget(
            "worker",
            Optional.empty(),
            Optional.empty(),
            Path.of("/state/acme/logs/worker.out.log"),
            Path.of("/state/acme/logs/worker.err.log")
        );
        ManagedProcessRecord workerRec = new ManagedProcessRecord.Running(7001L, T0, List.of("node", "worker.js"), Optional.empty(), workerOnly.stdoutLog(), workerOnly.stderrLog());
        ObservedProcess workerProc = new ObservedProcess(7001L, true, Optional.of(T0), Optional.of("node worker.js"), List.of("worker.js"), List.of(), Optional.empty(), Optional.of("node"));

        DiscoveryResult workerHealthy = DiscoveryEngine.discover(new DiscoveryInput(
            workerOnly,
            new DiscoveryEvidence.ManagedAlive(workerRec, workerProc, HealthCheck.None.INSTANCE, Optional.empty()),
            T1
        ));
        Assert.assertEquals(ProcessLifecycleState.RUNNING, workerHealthy.lifecycle(), "no port/healthPath is RUNNING whenever process is alive");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), workerHealthy.health(), "no port/healthPath is HEALTHY whenever process is alive");
    }

    public static void testMatchesManagedProcessAndDiscoveryEvidenceInvariants() {
        ProcessTarget target = new ProcessTarget(
            "orders",
            Optional.of(9001),
            Optional.of("http://127.0.0.1:9001/actuator/health"),
            Path.of("/state/acme/logs/orders.out.log"),
            Path.of("/state/acme/logs/orders.err.log")
        );
        ManagedProcessRecord deadManaged = new ManagedProcessRecord.Running(
            1111L,
            T0,
            List.of("java", "-jar", "orders.jar"),
            Optional.empty(),
            target.stdoutLog(),
            target.stderrLog()
        );

        // 1. Alive process with matching PID and startTime within tolerance matches
        ObservedProcess matchingProc = new ObservedProcess(
            1111L, true, Optional.of(T0.plusSeconds(5)), Optional.of("java -jar orders.jar"),
            List.of(), List.of(), Optional.empty(), Optional.of("java")
        );
        Assert.assertTrue(DiscoveryEngine.matchesManagedProcess(deadManaged, matchingProc), "matching alive process");

        // 2. Dead process, wrong PID, or OS-recycled PID (newer startTime > 60s) do NOT match
        ObservedProcess exitedProc = new ObservedProcess(
            1111L, false, Optional.of(T0), Optional.of("java -jar orders.jar"),
            List.of(), List.of(), Optional.empty(), Optional.of("java")
        );
        Assert.assertFalse(DiscoveryEngine.matchesManagedProcess(deadManaged, exitedProc), "dead process does not match");

        ObservedProcess differentPid = new ObservedProcess(
            5510L, true, Optional.of(T0), Optional.of("java -jar orders.jar"),
            List.of(), List.of(), Optional.empty(), Optional.of("java")
        );
        Assert.assertFalse(DiscoveryEngine.matchesManagedProcess(deadManaged, differentPid), "different PID does not match");

        Instant muchLater = T0.plusSeconds(7200);
        ObservedProcess recycledIdeProc = new ObservedProcess(
            1111L,
            true,
            Optional.of(muchLater),
            Optional.of("java -Dserver.port=9001 com.acme.OrdersApp"),
            List.of(),
            List.of(new ParentProcess(2200L, Optional.of("idea64.exe"), Optional.of("idea64.exe"))),
            Optional.empty(),
            Optional.of("java")
        );
        Assert.assertFalse(DiscoveryEngine.matchesManagedProcess(deadManaged, recycledIdeProc), "recycled PID with newer startTime does not match");

        // 3. ManagedAlive enforces the match invariant at construction time
        boolean rejectedMismatch = false;
        try {
            new DiscoveryEvidence.ManagedAlive(deadManaged, recycledIdeProc, HealthCheck.None.INSTANCE, Optional.empty());
        } catch (IllegalArgumentException expected) {
            rejectedMismatch = true;
        }
        Assert.assertTrue(rejectedMismatch, "ManagedAlive rejects recycled/mismatched process");

        // 4. When shell sees a recycled PID listening on the port, it supplies PortOccupied -> UNMANAGED (IDE)
        DiscoveryResult recycledIde = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.PortOccupied(
                new PortBinding(9001, Optional.of(1111L), "127.0.0.1:9001"),
                Optional.of(recycledIdeProc),
                new HealthCheck.HttpResult(200, "OK")
            ),
            muchLater.plusSeconds(10)
        ));
        Assert.assertEquals(Ownership.UNMANAGED, recycledIde.ownership(), "recycled PID from IDE classified as UNMANAGED");
        Assert.assertEquals(Optional.of("IDE"), recycledIde.provenance(), "recycled PID has IDE provenance");
        Assert.assertEquals(ProcessLifecycleState.RUNNING, recycledIde.lifecycle(), "recycled PID is RUNNING");
        Assert.assertEquals(Optional.of(HealthStatus.HEALTHY), recycledIde.health(), "recycled PID is HEALTHY");

        // 5. Dead managed record with free port -> ManagedDead -> MANAGED CRASHED
        DiscoveryResult stillCrashed = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.ManagedDead(deadManaged),
            T2
        ));
        Assert.assertEquals(Ownership.MANAGED, stillCrashed.ownership(), "dead managed record with free port remains MANAGED");
        Assert.assertEquals(ProcessLifecycleState.CRASHED, stillCrashed.lifecycle(), "dead managed record with free port remains CRASHED");
        Assert.assertEquals(Optional.empty(), stillCrashed.health(), "crashed process has no health");
        Assert.assertEquals(Optional.of(1111L), stillCrashed.pid(), "crashed managed pid retained");
    }
}
