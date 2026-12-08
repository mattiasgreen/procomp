package procomp.shell;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.common.Unit;
import procomp.core.diagnostics.CommandKind;
import procomp.core.diagnostics.DiagnosticEvent;
import procomp.core.process.DiscoveryEngine;
import procomp.core.process.DiscoveryEvidence;
import procomp.core.process.DiscoveryInput;
import procomp.core.process.DiscoveryResult;
import procomp.core.process.HealthCheck;
import procomp.core.process.HostMemory;
import procomp.core.process.InspectionReport;
import procomp.core.process.ManagedProcessRecord;
import procomp.core.process.ObservedProcess;
import procomp.core.process.Ownership;
import procomp.core.process.PortBinding;
import procomp.core.process.PortSnapshot;
import procomp.core.process.ProcessLifecycleState;
import procomp.core.process.ProcessMemory;
import procomp.core.process.ProcessPlanner;
import procomp.core.process.ProcessPlanner.RestartAction;
import procomp.core.process.ProcessPlanner.StartAction;
import procomp.core.process.ProcessPlanner.StopAction;
import procomp.core.process.ProcessState;
import procomp.core.process.ProcessTarget;
import procomp.core.project.GatewayDefinition;
import procomp.core.project.ServiceDefinition;
import procomp.shell.ports.Clock;
import procomp.shell.ports.HttpClient;
import procomp.shell.ports.HttpClient.HttpResponseData;
import procomp.shell.ports.PortScanner;
import procomp.shell.ports.ProcessKey;
import procomp.shell.ports.ProcessRunner;
import procomp.shell.ports.ProcessRunner.SpawnRequest;
import procomp.shell.ports.ProcessRunner.SpawnedProcess;
import procomp.shell.ports.ProgressObserver;
import procomp.shell.ports.ProgressObserver.DiagnosticCategory;
import procomp.shell.ports.ProgressObserver.ProgressEvent;
import procomp.shell.ports.ProjectFiles;
import procomp.shell.ports.ProjectFiles.ArtifactInfo;
import procomp.shell.ports.StateStore;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Package-private, target-agnostic lifecycle orchestrator for Service and Gateway Processes:
 * read-only Discovery, Inspection, 4-phase start orchestration (Discovery, fail-fast conflict
 * Inspection, launch-plan validation, spawn/reuse, and health waiting), and stop orchestration.
 */
final class ProcessLifecycle {

    static final Duration DEFAULT_HEALTH_CHECK_TIMEOUT = Duration.ofSeconds(2);
    static final Duration DEFAULT_HEALTH_CHECK_INTERVAL = Duration.ofMillis(200);
    static final int DEFAULT_START_CONCURRENCY = 3;
    static final int DEFAULT_STOP_CONCURRENCY = 8;

    private final StateStore stateStore;
    private final ProcessRunner processRunner;
    private final PortScanner portScanner;
    private final HttpClient httpClient;
    private final ProjectFiles projectFiles;
    private final Clock clock;
    private final ProgressObserver observer;

    ProcessLifecycle(
        StateStore stateStore,
        ProcessRunner processRunner,
        PortScanner portScanner,
        HttpClient httpClient,
        ProjectFiles projectFiles,
        Clock clock,
        ProgressObserver observer
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore must not be null");
        this.processRunner = Objects.requireNonNull(processRunner, "processRunner must not be null");
        this.portScanner = Objects.requireNonNull(portScanner, "portScanner must not be null");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient must not be null");
        this.projectFiles = Objects.requireNonNull(projectFiles, "projectFiles must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.observer = Objects.requireNonNull(observer, "observer must not be null");
    }

    Path logPath(String projectName, ProcessKey key, boolean stderr) {
        return stateStore.logPath(projectName, key, stderr);
    }

    ProcessTarget targetForService(String projectName, ServiceDefinition service) {
        Path outLog = stateStore.logPath(projectName, ProcessKey.service(service.name()), false);
        Path errLog = stateStore.logPath(projectName, ProcessKey.service(service.name()), true);
        return ProcessTarget.forService(service, outLog, errLog);
    }

    ProcessTarget targetForGateway(String projectName, Optional<GatewayDefinition> gateway) {
        Path outLog = stateStore.logPath(projectName, ProcessKey.gateway(), false);
        Path errLog = stateStore.logPath(projectName, ProcessKey.gateway(), true);
        return gateway
            .map(gw -> ProcessTarget.forGateway(gw, outLog, errLog))
            .orElseGet(() -> new ProcessTarget("gateway", Optional.empty(), Optional.empty(), outLog, errLog));
    }

    Result<PortSnapshot, DomainError> snapshotPorts(Set<Integer> ports) {
        return portScanner.findListeners(ports, observer)
            .map(bindings -> new PortSnapshot(ports, bindings));
    }

    boolean needsPortScan(Optional<ManagedProcessRecord> managedRecord) {
        if (managedRecord.isEmpty()) {
            return true;
        }
        ManagedProcessRecord rec = managedRecord.get();
        Result<Optional<ObservedProcess>, DomainError> snapRes = processRunner.inspect(rec.pid());
        if (snapRes instanceof Result.Ok<Optional<ObservedProcess>, DomainError>(Optional<ObservedProcess> obs)) {
            return obs.filter(p -> DiscoveryEngine.matchesManagedProcess(rec, p)).isEmpty();
        }
        return false;
    }

    Result<Optional<ManagedProcessRecord>, DomainError> readManagedServiceRecord(
        String projectName,
        String serviceName
    ) {
        return stateStore.readManagedProcess(projectName, ProcessKey.service(serviceName));
    }

    Result<Optional<ManagedProcessRecord>, DomainError> readManagedGatewayRecord(String projectName) {
        return stateStore.readManagedProcess(projectName, ProcessKey.gateway());
    }

    Map<Long, Long> snapshotRssBytes() {
        Map<Long, Long> snapshot = processRunner.snapshotRssBytes();
        if (snapshot.isEmpty()) {
            observer.diagnostic(DiagnosticCategory.DISCOVERY, "batch RSS snapshot returned no entries");
        } else {
            observer.diagnostic(DiagnosticCategory.DISCOVERY, "batch RSS snapshot captured " + snapshot.size() + " processes");
        }
        return snapshot;
    }

    Map<Long, ProcessMemory> snapshotProcessMemory() {
        Map<Long, ProcessMemory> snapshot = processRunner.snapshotProcessMemory();
        if (snapshot.isEmpty()) {
            observer.diagnostic(DiagnosticCategory.DISCOVERY, "batch memory snapshot returned no entries");
        } else {
            observer.diagnostic(DiagnosticCategory.DISCOVERY, "batch memory snapshot captured " + snapshot.size() + " processes");
        }
        return snapshot;
    }

    Optional<HostMemory> snapshotHostMemory() {
        return processRunner.snapshotHostMemory();
    }

    Optional<Long> currentPid() {
        return processRunner.currentPid();
    }

    Result<String, DomainError> runJvmGc(long pid, Duration timeout) {
        return processRunner.runJvmGc(pid, timeout);
    }

    Optional<Long> resolveRssBytes(DiscoveryResult discovery, Map<Long, Long> rssSnapshot) {
        Optional<Long> resolved = DiscoveryEngine.resolveRssBytes(discovery, rssSnapshot);
        if (resolved.isEmpty() && discovery.lifecycle().isLive() && discovery.pid().isPresent()) {
            observer.diagnostic(
                DiagnosticCategory.DISCOVERY,
                discovery.target() + ": RSS unavailable for PID " + discovery.pid().get()
            );
        }
        return resolved;
    }

    ProcessMemory resolveProcessMemory(DiscoveryResult discovery, Map<Long, ProcessMemory> memorySnapshot) {
        ProcessMemory resolved = DiscoveryEngine.resolveProcessMemory(discovery, memorySnapshot);
        if (resolved.rssBytes().isEmpty() && discovery.lifecycle().isLive() && discovery.pid().isPresent()) {
            observer.diagnostic(
                DiagnosticCategory.DISCOVERY,
                discovery.target() + ": RSS unavailable for PID " + discovery.pid().get()
            );
        }
        return resolved;
    }

    Result<DiscoveryContext, DomainError> discoverService(String projectName, ServiceDefinition service) {
        return discoverService(projectName, service, PortSnapshot.NONE);
    }

    Result<DiscoveryContext, DomainError> discoverService(
        String projectName,
        ServiceDefinition service,
        PortSnapshot portSnapshot
    ) {
        ProcessTarget target = targetForService(projectName, service);
        return discoverTarget(projectName, ProcessKey.service(service.name()), target, Optional.of(service), portSnapshot);
    }

    Result<DiscoveryContext, DomainError> discoverService(
        String projectName,
        ServiceDefinition service,
        Optional<ManagedProcessRecord> preReadManagedRecord,
        PortSnapshot portSnapshot
    ) {
        ProcessTarget target = targetForService(projectName, service);
        return discoverTargetWithManagedRecord(
            target,
            Optional.of(service),
            preReadManagedRecord,
            portSnapshot
        );
    }

    Result<DiscoveryContext, DomainError> discoverGateway(String projectName, GatewayDefinition gateway) {
        return discoverGateway(projectName, Optional.of(gateway));
    }

    Result<DiscoveryContext, DomainError> discoverGateway(
        String projectName,
        GatewayDefinition gateway,
        Optional<ManagedProcessRecord> preReadManagedRecord,
        PortSnapshot portSnapshot
    ) {
        ProcessTarget target = targetForGateway(projectName, Optional.of(gateway));
        return discoverTargetWithManagedRecord(target, Optional.empty(), preReadManagedRecord, portSnapshot);
    }

    Result<DiscoveryContext, DomainError> discoverGateway(String projectName, Optional<GatewayDefinition> gateway) {
        ProcessTarget target = targetForGateway(projectName, gateway);
        return discoverTarget(projectName, ProcessKey.gateway(), target, Optional.empty(), PortSnapshot.NONE);
    }

    Result<DiscoveryContext, DomainError> discoverTarget(
        String projectName,
        ProcessKey key,
        ProcessTarget target,
        Optional<ServiceDefinition> serviceOpt
    ) {
        return discoverTarget(projectName, key, target, serviceOpt, PortSnapshot.NONE);
    }

    Result<DiscoveryContext, DomainError> discoverTarget(
        String projectName,
        ProcessKey key,
        ProcessTarget target,
        Optional<ServiceDefinition> serviceOpt,
        PortSnapshot portSnapshot
    ) {
        Result<Optional<ManagedProcessRecord>, DomainError> recRes =
            stateStore.readManagedProcess(projectName, key);
        if (recRes instanceof Result.Err<Optional<ManagedProcessRecord>, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        Optional<ManagedProcessRecord> managedRecord = ((Result.Ok<Optional<ManagedProcessRecord>, DomainError>) recRes).value();
        return discoverTargetWithManagedRecord(target, serviceOpt, managedRecord, portSnapshot);
    }

    private Result<DiscoveryContext, DomainError> discoverTargetWithManagedRecord(
        ProcessTarget target,
        Optional<ServiceDefinition> serviceOpt,
        Optional<ManagedProcessRecord> managedRecord,
        PortSnapshot portSnapshot
    ) {
        if (managedRecord.isPresent()) {
            ManagedProcessRecord rec = managedRecord.get();
            Result<Optional<ObservedProcess>, DomainError> snapRes = processRunner.inspect(rec.pid());
            if (snapRes instanceof Result.Err<Optional<ObservedProcess>, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            Optional<ObservedProcess> matched = ((Result.Ok<Optional<ObservedProcess>, DomainError>) snapRes).value()
                .filter(p -> DiscoveryEngine.matchesManagedProcess(rec, p));

            if (matched.isPresent()) {
                return finishAliveManagedDiscovery(target, serviceOpt, rec, matched.get());
            }
            // Managed PID is dead or recycled (e.g. after machine reboot): check whether a live
            // Unmanaged (IDE/shell) or Conflict process is now listening on the target port.
            return discoverByPortListener(target, managedRecord, portSnapshot);
        }

        return discoverByPortListener(target, Optional.empty(), portSnapshot);
    }

    private Result<DiscoveryContext, DomainError> finishAliveManagedDiscovery(
        ProcessTarget target,
        Optional<ServiceDefinition> serviceOpt,
        ManagedProcessRecord rec,
        ObservedProcess aliveProc
    ) {
        Instant now = clock.now();
        boolean activelyStopping = DiscoveryEngine.isActivelyStopping(rec, now);

        HealthCheck healthCheck = HealthCheck.None.INSTANCE;
        Optional<Instant> latestArtifactTs = Optional.empty();
        if (!activelyStopping) {
            healthCheck = checkHealth(target, false);
            if (serviceOpt.isPresent()) {
                Result<Optional<ArtifactInfo>, DomainError> artRes = findLatestArtifact(serviceOpt.get());
                if (artRes instanceof Result.Err<Optional<ArtifactInfo>, DomainError>(DomainError err)) {
                    return Result.err(err);
                }
                latestArtifactTs = ((Result.Ok<Optional<ArtifactInfo>, DomainError>) artRes).value()
                    .map(ArtifactInfo::lastModified);
            }
        }

        DiscoveryResult discovery = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            new DiscoveryEvidence.ManagedAlive(rec, aliveProc, healthCheck, latestArtifactTs),
            now
        ));
        observer.diagnostic(
            DiagnosticCategory.DISCOVERY,
            target.name() + ": managed record PID " + rec.pid() + " -> " + discovery.ownership()
                + " / " + discovery.lifecycle() + discovery.health().map(h -> " (" + h + ")").orElse("")
        );
        return Result.ok(new DiscoveryContext(target, Optional.of(rec), discovery));
    }

    private Result<DiscoveryContext, DomainError> discoverByPortListener(
        ProcessTarget target,
        Optional<ManagedProcessRecord> managedRecord,
        PortSnapshot portSnapshot
    ) {
        Optional<DiscoveryEvidence.PortOccupied> occupied = Optional.empty();
        if (target.port().isPresent()) {
            Result<Optional<DiscoveryEvidence.PortOccupied>, DomainError> occRes =
                probePortListener(target, target.port().get(), portSnapshot);
            if (occRes instanceof Result.Err<Optional<DiscoveryEvidence.PortOccupied>, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            occupied = ((Result.Ok<Optional<DiscoveryEvidence.PortOccupied>, DomainError>) occRes).value();
        }

        DiscoveryEvidence evidence = occupied.<DiscoveryEvidence>map(o -> o)
            .orElseGet(() -> managedRecord.<DiscoveryEvidence>map(DiscoveryEvidence.ManagedDead::new)
                .orElse(DiscoveryEvidence.PortFree.INSTANCE));

        DiscoveryResult discovery = DiscoveryEngine.discover(new DiscoveryInput(
            target,
            evidence,
            clock.now()
        ));
        observer.diagnostic(
            DiagnosticCategory.DISCOVERY,
            target.name() + ": " + discovery.ownership() + " / " + discovery.lifecycle()
                + discovery.health().map(h -> " (" + h + ")").orElse("")
                + discovery.pid().map(p -> " (PID " + p + ")").orElse("")
        );
        return Result.ok(new DiscoveryContext(target, managedRecord, discovery));
    }

    private Result<Optional<DiscoveryEvidence.PortOccupied>, DomainError> probePortListener(
        ProcessTarget target,
        int port,
        PortSnapshot portSnapshot
    ) {
        Result<Optional<PortBinding>, DomainError> bindingRes = resolvePortBinding(port, portSnapshot);
        if (bindingRes instanceof Result.Err<Optional<PortBinding>, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        Optional<PortBinding> portBinding = ((Result.Ok<Optional<PortBinding>, DomainError>) bindingRes).value();
        if (portBinding.isEmpty()) {
            observer.diagnostic(DiagnosticCategory.DISCOVERY, target.name() + ": port " + port + " free");
            return Result.ok(Optional.empty());
        }

        PortBinding listener = portBinding.get();
        observer.diagnostic(
            DiagnosticCategory.DISCOVERY,
            target.name() + ": port " + port + " listener found (PID "
                + listener.pid().map(Object::toString).orElse("unknown") + ")"
        );
        Optional<ObservedProcess> observed = Optional.empty();
        if (listener.pid().isPresent()) {
            Result<Optional<ObservedProcess>, DomainError> snapRes = processRunner.inspect(listener.pid().get());
            if (snapRes instanceof Result.Err<Optional<ObservedProcess>, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            observed = ((Result.Ok<Optional<ObservedProcess>, DomainError>) snapRes).value();
        }
        // On Windows, netstat can briefly report a LISTENING socket for a just-terminated PID
        // after the process is dead and its managed record has been removed. If the PID is
        // no longer alive AND the port is not accepting TCP connections, treat it as a lingering dead socket.
        if (listener.pid().isPresent()
            && observed.isEmpty()
            && !portScanner.isTcpListening(port, Duration.ofMillis(100))) {
            observer.diagnostic(
                DiagnosticCategory.DISCOVERY,
                target.name() + ": port " + port + " listener PID " + listener.pid().get()
                    + " is no longer alive and port is not accepting connections — ignoring lingering dead-PID OS socket"
            );
            return Result.ok(Optional.empty());
        }
        HealthCheck healthCheck = checkHealth(target, true);
        return Result.ok(Optional.of(new DiscoveryEvidence.PortOccupied(listener, observed, healthCheck)));
    }

    private Result<Optional<PortBinding>, DomainError> resolvePortBinding(
        int port,
        PortSnapshot portSnapshot
    ) {
        if (portSnapshot.covers(port)) {
            return Result.ok(portSnapshot.listenerOn(port));
        }
        return portScanner.findListener(port);
    }

    InspectionReport inspect(
        DiscoveryContext ctx,
        Optional<String> desiredRoute,
        Optional<String> liveGatewayRoute
    ) {
        DiscoveryResult disc = ctx.discovery();
        Map<Long, ProcessMemory> memoryMap = Map.of();
        if (disc.lifecycle().isLive()
            && disc.pid().isPresent()
            && (disc.process().flatMap(ObservedProcess::rssBytes).isEmpty()
                || disc.process().flatMap(ObservedProcess::privateBytes).isEmpty())) {
            memoryMap = snapshotProcessMemory();
        }
        InspectionReport report = DiscoveryEngine.inspectWithMemory(
            ctx.target(),
            disc,
            ctx.managedRecord(),
            desiredRoute,
            liveGatewayRoute,
            clock.now(),
            memoryMap
        );
        if (report.rssBytes().isEmpty() && disc.lifecycle().isLive() && disc.pid().isPresent()) {
            observer.diagnostic(
                DiagnosticCategory.DISCOVERY,
                disc.target() + ": RSS unavailable for PID " + disc.pid().get()
            );
        }
        return report;
    }

    /**
     * Unified 4-phase start orchestration:
     * 1. Pre-start Discovery + fail-fast Conflict Inspection across all targets.
     * 2. Pre-spawn launch-plan validation across all SPAWN targets before spawning any.
     * 3. Execute spawn or reuse decisions with progress notifications.
     * 4. Re-discover (when detached) or wait until HEALTHY.
     */
    Result<List<TargetStartOutcome>, DomainError> startTargets(
        String projectName,
        List<StartTargetSpec> targets,
        boolean detach,
        Duration timeout
    ) {
        Result<StartBatchResult, DomainError> res =
            startTargetsBatch(projectName, targets, detach, timeout, DEFAULT_START_CONCURRENCY);
        if (res.isErr()) {
            return res.castError();
        }
        StartBatchResult batch = ((Result.Ok<StartBatchResult, DomainError>) res).value();
        if (!batch.failures().isEmpty()) {
            return Result.err(batch.failures().get(0).error());
        }
        return Result.ok(batch.outcomes());
    }

    /**
     * Bounded-wave, continue-on-error 4-phase start orchestration:
     * 1. Parallel pre-start Discovery + fail-fast Conflict & STOPPING checks across all targets.
     * 2. Pre-spawn launch-plan validation across all SPAWN targets before spawning any.
     * 3 & 4. Immediate reuse of already-HEALTHY targets (zero wave slots), plus bounded startup waves
     *        ({@code maxConcurrency = jobs}) running spawn + per-target health wait (or detached spawn).
     */
    Result<StartBatchResult, DomainError> startTargetsBatch(
        String projectName,
        List<StartTargetSpec> targets,
        boolean detach,
        Duration timeout,
        int jobs
    ) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        Objects.requireNonNull(targets, "targets must not be null");
        Objects.requireNonNull(timeout, "timeout must not be null");
        if (jobs < 1) {
            return Result.err(DomainError.of("INVALID_JOBS", "Concurrency limit must be >= 1"));
        }
        if (targets.isEmpty()) {
            return Result.ok(new StartBatchResult(List.of(), List.of()));
        }

        // 1. Parallel read-only pre-start Discovery across all targets before spawning anything
        List<Result<DiscoveryContext, DomainError>> discResults;
        try {
            discResults = ParallelBatch.run(targets, DEFAULT_STOP_CONCURRENCY, spec -> spec.discoverer().get());
        } catch (ParallelBatch.BatchInterruptedException e) {
            return Result.err(DomainError.of("INTERRUPTED", "Interrupted during pre-start Discovery"));
        }

        Map<String, DiscoveryContext> preDiscovery = new LinkedHashMap<>();
        List<InspectionReport> conflicts = new ArrayList<>();
        Optional<StartTargetSpec> firstConflictSpec = Optional.empty();
        List<String> stoppingTargets = new ArrayList<>();
        Optional<StartTargetSpec> firstStoppingSpec = Optional.empty();
        for (int i = 0; i < targets.size(); i++) {
            StartTargetSpec spec = targets.get(i);
            Result<DiscoveryContext, DomainError> discRes = discResults.get(i);
            if (discRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            DiscoveryContext ctx = ((Result.Ok<DiscoveryContext, DomainError>) discRes).value();
            preDiscovery.put(spec.id(), ctx);
            StartAction action = ProcessPlanner.planStart(ctx.discovery());
            if (action == StartAction.FAIL_CONFLICT) {
                if (firstConflictSpec.isEmpty()) {
                    firstConflictSpec = Optional.of(spec);
                }
                conflicts.add(inspect(ctx, spec.desiredRoute(), Optional.empty()));
            } else if (action == StartAction.FAIL_STOPPING) {
                if (firstStoppingSpec.isEmpty()) {
                    firstStoppingSpec = Optional.of(spec);
                }
                stoppingTargets.add(spec.id());
            }
        }

        if (firstConflictSpec.isPresent()) {
            return Result.err(conflictError(conflicts, firstConflictSpec.get()));
        }
        if (firstStoppingSpec.isPresent()) {
            return Result.err(stoppingError(stoppingTargets, firstStoppingSpec.get(), "start"));
        }

        // 2. Pre-spawn validation & launch plan preparation for all SPAWN targets before spawning any
        Map<String, LaunchPlan> launchPlans = new LinkedHashMap<>();
        for (StartTargetSpec spec : targets) {
            DiscoveryContext ctx = Objects.requireNonNull(preDiscovery.get(spec.id()));
            if (ProcessPlanner.planStart(ctx.discovery()) == StartAction.SPAWN) {
                Result<LaunchPlan, DomainError> planRes = spec.launchPlanner().get();
                if (planRes instanceof Result.Err<LaunchPlan, DomainError>(DomainError err)) {
                    return Result.err(err);
                }
                launchPlans.put(spec.id(), ((Result.Ok<LaunchPlan, DomainError>) planRes).value());
            }
        }

        // 3 & 4. Immediate REUSE_HEALTHY (no wave slot), bounded waves for SPAWN / REUSE_WAIT
        Map<String, TargetStartOutcome> outcomeById = new LinkedHashMap<>();
        Map<String, TargetBatchFailure> failureById = new LinkedHashMap<>();
        List<StartTargetSpec> waveTargets = new ArrayList<>();

        for (StartTargetSpec spec : targets) {
            DiscoveryContext ctx = Objects.requireNonNull(preDiscovery.get(spec.id()));
            StartAction action = ProcessPlanner.planStart(ctx.discovery());
            if (action == StartAction.REUSE_HEALTHY) {
                TargetStartDisposition disp = ctx.discovery().ownership() == Ownership.MANAGED
                    ? TargetStartDisposition.REUSED_MANAGED
                    : TargetStartDisposition.REUSED_UNMANAGED;
                observer.onEvent(new ProgressEvent.StatusMessage(
                    spec.id(),
                    "Reusing existing " + ctx.discovery().ownership().name()
                        + ctx.discovery().pid()
                            .map(p -> " " + spec.processNoun() + " (PID " + p + ", HEALTHY)")
                            .orElse(" " + spec.processNoun() + " (HEALTHY)")
                ));
                outcomeById.put(spec.id(), new TargetStartOutcome(spec.id(), disp, ctx.discovery()));
            } else {
                waveTargets.add(spec);
            }
        }

        if (!waveTargets.isEmpty()) {
            if (detach) {
                for (StartTargetSpec spec : waveTargets) {
                    DiscoveryContext ctx = Objects.requireNonNull(preDiscovery.get(spec.id()));
                    StartAction action = ProcessPlanner.planStart(ctx.discovery());
                    TargetStartDisposition disp;
                    if (action == StartAction.SPAWN) {
                        LaunchPlan plan = Objects.requireNonNull(launchPlans.get(spec.id()));
                        Result<SpawnedProcess, DomainError> spawnRes = spawnAndRecord(
                            projectName, spec.key(), plan.spawnRequest(), plan.artifactTimestamp()
                        );
                        if (spawnRes instanceof Result.Err<SpawnedProcess, DomainError>(DomainError err)) {
                            failureById.put(spec.id(), new TargetBatchFailure(spec.id(), err));
                            continue;
                        }
                        SpawnedProcess spawned = ((Result.Ok<SpawnedProcess, DomainError>) spawnRes).value();
                        disp = TargetStartDisposition.SPAWNED;
                        observer.onEvent(new ProgressEvent.StatusMessage(
                            spec.id(),
                            "Spawned Managed " + spec.processNoun() + " (PID " + spawned.pid() + ")"
                        ));
                    } else {
                        disp = ctx.discovery().ownership() == Ownership.MANAGED
                            ? TargetStartDisposition.REUSED_MANAGED
                            : TargetStartDisposition.REUSED_UNMANAGED;
                        observer.onEvent(new ProgressEvent.StatusMessage(
                            spec.id(),
                            "Reusing existing " + ctx.discovery().ownership().name()
                                + ctx.discovery().pid()
                                    .map(p -> " " + spec.processNoun() + " (PID " + p + ", RUNNING/UNHEALTHY)")
                                    .orElse(" " + spec.processNoun() + " (RUNNING/UNHEALTHY)")
                        ));
                    }
                    Result<DiscoveryContext, DomainError> discRes = spec.discoverer().get();
                    if (discRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
                        failureById.put(spec.id(), new TargetBatchFailure(spec.id(), err));
                    } else {
                        outcomeById.put(
                            spec.id(),
                            new TargetStartOutcome(spec.id(), disp, ((Result.Ok<DiscoveryContext, DomainError>) discRes).value().discovery())
                        );
                    }
                }
            } else {
                // Bounded startup waves: acquire permit and spawn in deterministic order on the calling thread,
                // then run per-target health waits concurrently on virtual threads, releasing each permit when ready.
                java.util.concurrent.Semaphore permits = new java.util.concurrent.Semaphore(jobs);
                List<java.util.concurrent.Future<Result<TargetStartOutcome, TargetBatchFailure>>> futures =
                    new ArrayList<>(waveTargets.size());
                try (java.util.concurrent.ExecutorService waveExec = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                    for (StartTargetSpec spec : waveTargets) {
                        permits.acquire();
                        DiscoveryContext ctx = Objects.requireNonNull(preDiscovery.get(spec.id()));
                        StartAction action = ProcessPlanner.planStart(ctx.discovery());
                        TargetStartDisposition disp;
                        if (action == StartAction.SPAWN) {
                            LaunchPlan plan = Objects.requireNonNull(launchPlans.get(spec.id()));
                            Result<SpawnedProcess, DomainError> spawnRes = spawnAndRecord(
                                projectName, spec.key(), plan.spawnRequest(), plan.artifactTimestamp()
                            );
                            if (spawnRes instanceof Result.Err<SpawnedProcess, DomainError>(DomainError err)) {
                                permits.release();
                                failureById.put(spec.id(), new TargetBatchFailure(spec.id(), err));
                                continue;
                            }
                            SpawnedProcess spawned = ((Result.Ok<SpawnedProcess, DomainError>) spawnRes).value();
                            disp = TargetStartDisposition.SPAWNED;
                            observer.onEvent(new ProgressEvent.StatusMessage(
                                spec.id(),
                                "Spawned Managed " + spec.processNoun() + " (PID " + spawned.pid() + ")"
                            ));
                        } else {
                            disp = ctx.discovery().ownership() == Ownership.MANAGED
                                ? TargetStartDisposition.REUSED_MANAGED
                                : TargetStartDisposition.REUSED_UNMANAGED;
                            observer.onEvent(new ProgressEvent.StatusMessage(
                                spec.id(),
                                "Reusing existing " + ctx.discovery().ownership().name()
                                    + ctx.discovery().pid()
                                        .map(p -> " " + spec.processNoun() + " (PID " + p + ", STARTING)")
                                        .orElse(" " + spec.processNoun() + " (STARTING)")
                            ));
                        }
                        TargetStartDisposition finalDisp = disp;
                        futures.add(waveExec.submit(() -> {
                            try {
                                HealthWaitTarget healthTarget = new HealthWaitTarget(
                                    spec.id(),
                                    spec.detailKey(),
                                    spec.displayLabel(),
                                    spec.healthyMessage(),
                                    finalDisp == TargetStartDisposition.REUSED_UNMANAGED
                                        ? Ownership.UNMANAGED
                                        : Ownership.MANAGED,
                                    spec.discoverer()
                                );
                                Result<Map<String, DiscoveryResult>, DomainError> waitRes =
                                    waitUntilHealthy(timeout, List.of(healthTarget));
                                if (waitRes instanceof Result.Err<Map<String, DiscoveryResult>, DomainError>(DomainError err)) {
                                    return Result.err(new TargetBatchFailure(spec.id(), err));
                                }
                                DiscoveryResult healthy = Objects.requireNonNull(
                                    ((Result.Ok<Map<String, DiscoveryResult>, DomainError>) waitRes).value().get(spec.id())
                                );
                                return Result.ok(new TargetStartOutcome(spec.id(), finalDisp, healthy));
                            } finally {
                                permits.release();
                            }
                        }));
                    }
                    for (var future : futures) {
                        Result<TargetStartOutcome, TargetBatchFailure> item = future.get();
                        switch (item) {
                            case Result.Ok<TargetStartOutcome, TargetBatchFailure>(TargetStartOutcome ok) ->
                                outcomeById.put(ok.id(), ok);
                            case Result.Err<TargetStartOutcome, TargetBatchFailure>(TargetBatchFailure fail) ->
                                failureById.put(fail.id(), fail);
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return Result.err(DomainError.of("INTERRUPTED", "Interrupted while starting targets"));
                } catch (java.util.concurrent.ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof RuntimeException re) {
                        throw re;
                    }
                    if (cause instanceof Error err) {
                        throw err;
                    }
                    return Result.err(DomainError.of("START_ERROR", "Failed while starting targets: " + e.getMessage()));
                }
            }
        }

        List<TargetStartOutcome> outcomes = new ArrayList<>();
        List<TargetBatchFailure> failures = new ArrayList<>();
        for (StartTargetSpec spec : targets) {
            TargetStartOutcome ok = outcomeById.get(spec.id());
            if (ok != null) {
                outcomes.add(ok);
            } else {
                TargetBatchFailure fail = failureById.get(spec.id());
                if (fail != null) {
                    failures.add(fail);
                }
            }
        }
        return Result.ok(new StartBatchResult(outcomes, failures));
    }

    Result<List<TargetRestartOutcome>, DomainError> restartTargets(
        String projectName,
        List<StartTargetSpec> targets,
        boolean detach,
        Duration timeout,
        Duration gracefulTimeout
    ) {
        Result<RestartBatchResult, DomainError> res =
            restartTargetsBatch(projectName, targets, detach, timeout, gracefulTimeout, DEFAULT_START_CONCURRENCY);
        if (res.isErr()) {
            return res.castError();
        }
        RestartBatchResult batch = ((Result.Ok<RestartBatchResult, DomainError>) res).value();
        if (!batch.failures().isEmpty()) {
            return Result.err(batch.failures().get(0).error());
        }
        return Result.ok(batch.outcomes());
    }

    /**
     * Bounded-wave, continue-on-error 4-phase restart orchestration:
     * 1. Parallel pre-restart Discovery + fail-fast Conflict & STOPPING checks across all targets.
     * 2. Pre-stop launch-plan validation across all targets that will spawn before stopping anything.
     * 3. Parallel stop of Managed targets, clean CRASHED records, spare Unmanaged targets.
     * 4. Bounded startup waves ({@code maxConcurrency = jobs}) spawning & waiting for HEALTHY (or detached).
     */
    Result<RestartBatchResult, DomainError> restartTargetsBatch(
        String projectName,
        List<StartTargetSpec> targets,
        boolean detach,
        Duration timeout,
        Duration gracefulTimeout,
        int jobs
    ) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        Objects.requireNonNull(targets, "targets must not be null");
        Objects.requireNonNull(timeout, "timeout must not be null");
        Objects.requireNonNull(gracefulTimeout, "gracefulTimeout must not be null");
        if (jobs < 1) {
            return Result.err(DomainError.of("INVALID_JOBS", "Concurrency limit must be >= 1"));
        }
        if (targets.isEmpty()) {
            return Result.ok(new RestartBatchResult(List.of(), List.of()));
        }

        // 1. Parallel pre-restart Discovery + fail-fast Conflict and STOPPING checks
        List<Result<DiscoveryContext, DomainError>> discResults;
        try {
            discResults = ParallelBatch.run(targets, DEFAULT_STOP_CONCURRENCY, spec -> spec.discoverer().get());
        } catch (ParallelBatch.BatchInterruptedException e) {
            return Result.err(DomainError.of("INTERRUPTED", "Interrupted during pre-restart Discovery"));
        }

        Map<String, DiscoveryContext> preDiscovery = new LinkedHashMap<>();
        List<InspectionReport> conflicts = new ArrayList<>();
        Optional<StartTargetSpec> firstConflictSpec = Optional.empty();
        List<String> stoppingTargets = new ArrayList<>();
        Optional<StartTargetSpec> firstStoppingSpec = Optional.empty();
        for (int i = 0; i < targets.size(); i++) {
            StartTargetSpec spec = targets.get(i);
            Result<DiscoveryContext, DomainError> discRes = discResults.get(i);
            if (discRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            DiscoveryContext ctx = ((Result.Ok<DiscoveryContext, DomainError>) discRes).value();
            preDiscovery.put(spec.id(), ctx);
            RestartAction action = ProcessPlanner.planRestart(ctx.discovery());
            if (action == RestartAction.FAIL_CONFLICT) {
                if (firstConflictSpec.isEmpty()) {
                    firstConflictSpec = Optional.of(spec);
                }
                conflicts.add(inspect(ctx, spec.desiredRoute(), Optional.empty()));
            } else if (action == RestartAction.FAIL_STOPPING) {
                if (firstStoppingSpec.isEmpty()) {
                    firstStoppingSpec = Optional.of(spec);
                }
                stoppingTargets.add(spec.id());
            }
        }

        if (firstConflictSpec.isPresent()) {
            return Result.err(conflictError(conflicts, firstConflictSpec.get()));
        }
        if (firstStoppingSpec.isPresent()) {
            return Result.err(stoppingError(stoppingTargets, firstStoppingSpec.get(), "restart"));
        }

        // 2. Pre-stop launch-plan validation for every target that will be spawned
        Map<String, LaunchPlan> launchPlans = new LinkedHashMap<>();
        for (StartTargetSpec spec : targets) {
            DiscoveryContext ctx = Objects.requireNonNull(preDiscovery.get(spec.id()));
            RestartAction action = ProcessPlanner.planRestart(ctx.discovery());
            if (action == RestartAction.SPAWN
                || action == RestartAction.CLEAN_AND_SPAWN
                || action == RestartAction.STOP_AND_SPAWN) {
                Result<LaunchPlan, DomainError> planRes = spec.launchPlanner().get();
                if (planRes instanceof Result.Err<LaunchPlan, DomainError>(DomainError err)) {
                    return Result.err(err);
                }
                launchPlans.put(spec.id(), ((Result.Ok<LaunchPlan, DomainError>) planRes).value());
            }
        }

        // 3. Spare Unmanaged immediately, stop Managed targets in parallel
        Map<String, TargetRestartOutcome> outcomeById = new LinkedHashMap<>();
        Map<String, TargetBatchFailure> failureById = new LinkedHashMap<>();
        List<StartTargetSpec> toStop = new ArrayList<>();
        List<StartTargetSpec> toSpawn = new ArrayList<>();

        for (StartTargetSpec spec : targets) {
            DiscoveryContext ctx = Objects.requireNonNull(preDiscovery.get(spec.id()));
            RestartAction action = ProcessPlanner.planRestart(ctx.discovery());
            switch (action) {
                case SPARE_UNMANAGED -> {
                    observer.onEvent(new ProgressEvent.StatusMessage(
                        spec.id(),
                        "Spared Unmanaged " + spec.processNoun()
                            + ctx.discovery().pid().map(p -> " (PID " + p + ")").orElse("")
                    ));
                    outcomeById.put(
                        spec.id(),
                        new TargetRestartOutcome(spec.id(), TargetRestartDisposition.SPARED_UNMANAGED, ctx.discovery())
                    );
                }
                case STOP_AND_SPAWN -> toStop.add(spec);
                case SPAWN, CLEAN_AND_SPAWN -> toSpawn.add(spec);
                case FAIL_CONFLICT -> throw new IllegalStateException("Conflicts should have failed fast earlier");
                case FAIL_STOPPING -> throw new IllegalStateException("Stopping targets should have failed fast earlier");
            }
        }

        if (!toStop.isEmpty()) {
            List<Result<StartTargetSpec, TargetBatchFailure>> stopResults;
            try {
                stopResults = ParallelBatch.run(toStop, DEFAULT_STOP_CONCURRENCY, spec -> {
                    DiscoveryContext ctx = Objects.requireNonNull(preDiscovery.get(spec.id()));
                    ProcessState.Managed managed = (ProcessState.Managed) ctx.discovery().state();
                    long oldPid = managed.managedPid();
                    Result<Unit, DomainError> stopRes = stopManagedProcess(
                        projectName, spec.key(), ctx.managedRecord(), oldPid, true, gracefulTimeout
                    );
                    if (stopRes instanceof Result.Err<Unit, DomainError>(DomainError err)) {
                        return Result.err(new TargetBatchFailure(spec.id(), err));
                    }
                    observer.onEvent(new ProgressEvent.StatusMessage(
                        spec.id(),
                        "Stopped Managed " + spec.processNoun() + " (PID " + oldPid + ")"
                    ));
                    return Result.ok(spec);
                });
            } catch (ParallelBatch.BatchInterruptedException e) {
                return Result.err(DomainError.of("INTERRUPTED", "Interrupted while stopping targets for restart"));
            }
            for (Result<StartTargetSpec, TargetBatchFailure> item : stopResults) {
                switch (item) {
                    case Result.Ok<StartTargetSpec, TargetBatchFailure>(StartTargetSpec stopped) -> toSpawn.add(stopped);
                    case Result.Err<StartTargetSpec, TargetBatchFailure>(TargetBatchFailure fail) ->
                        failureById.put(fail.id(), fail);
                }
            }
        }

        // Preserve original target order for spawn waves
        List<StartTargetSpec> orderedToSpawn = new ArrayList<>(toSpawn.size());
        Set<String> spawnIds = new java.util.HashSet<>();
        for (StartTargetSpec s : toSpawn) {
            spawnIds.add(s.id());
        }
        for (StartTargetSpec spec : targets) {
            if (spawnIds.contains(spec.id())) {
                orderedToSpawn.add(spec);
            }
        }

        // 4. Bounded startup waves for spawning + health wait
        if (!orderedToSpawn.isEmpty()) {
            int waveConcurrency = detach ? DEFAULT_STOP_CONCURRENCY : jobs;
            List<Result<TargetRestartOutcome, TargetBatchFailure>> waveResults;
            try {
                waveResults = ParallelBatch.run(orderedToSpawn, waveConcurrency, spec -> {
                    DiscoveryContext ctx = Objects.requireNonNull(preDiscovery.get(spec.id()));
                    RestartAction action = ProcessPlanner.planRestart(ctx.discovery());
                    if (action == RestartAction.CLEAN_AND_SPAWN) {
                        Result<Unit, DomainError> delRes = stateStore.deleteManagedProcess(projectName, spec.key());
                        if (delRes instanceof Result.Err<Unit, DomainError>(DomainError err)) {
                            return Result.err(new TargetBatchFailure(spec.id(), err));
                        }
                    }
                    LaunchPlan plan = Objects.requireNonNull(launchPlans.get(spec.id()));
                    Result<SpawnedProcess, DomainError> spawnRes = spawnAndRecord(
                        projectName, spec.key(), plan.spawnRequest(), plan.artifactTimestamp()
                    );
                    if (spawnRes instanceof Result.Err<SpawnedProcess, DomainError>(DomainError err)) {
                        return Result.err(new TargetBatchFailure(spec.id(), err));
                    }
                    SpawnedProcess spawned = ((Result.Ok<SpawnedProcess, DomainError>) spawnRes).value();
                    TargetRestartDisposition disp = action == RestartAction.STOP_AND_SPAWN
                        ? TargetRestartDisposition.RESTARTED
                        : TargetRestartDisposition.SPAWNED;
                    observer.onEvent(new ProgressEvent.StatusMessage(
                        spec.id(),
                        (disp == TargetRestartDisposition.RESTARTED ? "Restarted Managed " : "Spawned Managed ")
                            + spec.processNoun() + " (PID " + spawned.pid() + ")"
                    ));

                    if (detach) {
                        Result<DiscoveryContext, DomainError> discRes = spec.discoverer().get();
                        if (discRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
                            return Result.err(new TargetBatchFailure(spec.id(), err));
                        }
                        return Result.ok(new TargetRestartOutcome(
                            spec.id(), disp, ((Result.Ok<DiscoveryContext, DomainError>) discRes).value().discovery()
                        ));
                    }

                    HealthWaitTarget healthTarget = new HealthWaitTarget(
                        spec.id(),
                        spec.detailKey(),
                        spec.displayLabel(),
                        spec.healthyMessage(),
                        Ownership.MANAGED,
                        spec.discoverer()
                    );
                    Result<Map<String, DiscoveryResult>, DomainError> waitRes =
                        waitUntilHealthy(timeout, List.of(healthTarget));
                    if (waitRes instanceof Result.Err<Map<String, DiscoveryResult>, DomainError>(DomainError err)) {
                        return Result.err(new TargetBatchFailure(spec.id(), err));
                    }
                    DiscoveryResult healthy = Objects.requireNonNull(
                        ((Result.Ok<Map<String, DiscoveryResult>, DomainError>) waitRes).value().get(spec.id())
                    );
                    return Result.ok(new TargetRestartOutcome(spec.id(), disp, healthy));
                });
            } catch (ParallelBatch.BatchInterruptedException e) {
                return Result.err(DomainError.of("INTERRUPTED", "Interrupted while restarting targets"));
            }

            for (Result<TargetRestartOutcome, TargetBatchFailure> item : waveResults) {
                switch (item) {
                    case Result.Ok<TargetRestartOutcome, TargetBatchFailure>(TargetRestartOutcome ok) ->
                        outcomeById.put(ok.id(), ok);
                    case Result.Err<TargetRestartOutcome, TargetBatchFailure>(TargetBatchFailure fail) ->
                        failureById.put(fail.id(), fail);
                }
            }
        }

        List<TargetRestartOutcome> outcomes = new ArrayList<>();
        List<TargetBatchFailure> failures = new ArrayList<>();
        for (StartTargetSpec spec : targets) {
            TargetRestartOutcome ok = outcomeById.get(spec.id());
            if (ok != null) {
                outcomes.add(ok);
            } else {
                TargetBatchFailure fail = failureById.get(spec.id());
                if (fail != null) {
                    failures.add(fail);
                }
            }
        }
        return Result.ok(new RestartBatchResult(outcomes, failures));
    }

    Result<TargetStopOutcome, DomainError> stopService(
        String projectName,
        ServiceDefinition service,
        boolean killConflict,
        Duration gracefulTimeout
    ) {
        ProcessTarget target = targetForService(projectName, service);
        return stopTarget(
            projectName,
            ProcessKey.service(service.name()),
            target,
            Optional.of(service),
            killConflict,
            gracefulTimeout,
            true
        );
    }

    Result<TargetStopOutcome, DomainError> stopServiceWithSnapshot(
        String projectName,
        ServiceDefinition service,
        Optional<ManagedProcessRecord> preReadRecord,
        PortSnapshot portSnapshot,
        boolean killConflict,
        Duration gracefulTimeout
    ) {
        ProcessTarget target = targetForService(projectName, service);
        Result<DiscoveryContext, DomainError> discRes =
            discoverService(projectName, service, preReadRecord, portSnapshot);
        if (discRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        return stopTargetWithDiscovery(
            projectName,
            ProcessKey.service(service.name()),
            target,
            ((Result.Ok<DiscoveryContext, DomainError>) discRes).value(),
            killConflict,
            gracefulTimeout,
            true
        );
    }

    Result<TargetStopOutcome, DomainError> stopGateway(
        String projectName,
        Optional<GatewayDefinition> gateway,
        Duration gracefulTimeout
    ) {
        ProcessTarget target = targetForGateway(projectName, gateway);
        return stopTarget(
            projectName,
            ProcessKey.gateway(),
            target,
            Optional.empty(),
            false,
            gracefulTimeout,
            false
        );
    }

    Result<TargetStopOutcome, DomainError> stopTarget(
        String projectName,
        ProcessKey key,
        ProcessTarget target,
        Optional<ServiceDefinition> serviceOpt,
        boolean killConflict,
        Duration gracefulTimeout,
        boolean emitSparedEvents
    ) {
        Result<DiscoveryContext, DomainError> discRes = discoverTarget(projectName, key, target, serviceOpt);
        if (discRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        return stopTargetWithDiscovery(
            projectName,
            key,
            target,
            ((Result.Ok<DiscoveryContext, DomainError>) discRes).value(),
            killConflict,
            gracefulTimeout,
            emitSparedEvents
        );
    }

    private Result<TargetStopOutcome, DomainError> stopTargetWithDiscovery(
        String projectName,
        ProcessKey key,
        ProcessTarget target,
        DiscoveryContext ctx,
        boolean killConflict,
        Duration gracefulTimeout,
        boolean emitSparedEvents
    ) {
        DiscoveryResult disc = ctx.discovery();
        StopAction action = ProcessPlanner.planStop(disc, killConflict);
        boolean isGateway = key instanceof ProcessKey.Gateway;

        return switch (action) {
            case KILL_MANAGED -> {
                ProcessState.Managed managed = (ProcessState.Managed) disc.state();
                long pid = managed.managedPid();
                boolean alive = !(managed instanceof ProcessState.Managed.Crashed);
                Result<Unit, DomainError> stopRes = stopManagedProcess(
                    projectName, key, ctx.managedRecord(), pid, alive, gracefulTimeout
                );
                if (stopRes instanceof Result.Err<Unit, DomainError>(DomainError err)) {
                    yield Result.err(err);
                }
                TargetStopDisposition disp = alive
                    ? TargetStopDisposition.STOPPED_MANAGED
                    : TargetStopDisposition.CLEANED_CRASHED;
                String message = isGateway
                    ? (disp == TargetStopDisposition.CLEANED_CRASHED
                        ? "Cleaned crashed Managed Gateway record (PID " + pid + ")"
                        : "Stopped Managed Gateway (PID " + pid + ")")
                    : (disp == TargetStopDisposition.CLEANED_CRASHED
                        ? "Cleaned crashed Managed record (PID " + pid + ")"
                        : "Stopped Managed Process (PID " + pid + ")");
                observer.onEvent(new ProgressEvent.StatusMessage(target.name(), message));
                yield Result.ok(new TargetStopOutcome(disp, disc));
            }
            case SPARE_UNMANAGED -> {
                if (emitSparedEvents) {
                    observer.onEvent(new ProgressEvent.StatusMessage(
                        target.name(),
                        "Spared Unmanaged Process" + disc.pid().map(p -> " (PID " + p + ")").orElse("")
                    ));
                }
                yield Result.ok(new TargetStopOutcome(TargetStopDisposition.SPARED_UNMANAGED, disc));
            }
            case SPARE_CONFLICT -> {
                if (emitSparedEvents) {
                    observer.onEvent(new ProgressEvent.StatusMessage(
                        target.name(),
                        "Spared Conflict Process" + disc.pid().map(p -> " (PID " + p + ")").orElse("")
                    ));
                }
                yield Result.ok(new TargetStopOutcome(TargetStopDisposition.SPARED_CONFLICT, disc));
            }
            case KILL_CONFLICT_WITH_CONSENT -> killConflictWithConsent(projectName, key, target, ctx, gracefulTimeout);
            case ALREADY_STOPPED -> {
                if (ctx.managedRecord().isPresent()) {
                    Result<Unit, DomainError> cleanRes = stateStore.deleteManagedProcess(projectName, key);
                    if (cleanRes instanceof Result.Err<Unit, DomainError>(DomainError err)) {
                        yield Result.err(err);
                    }
                }
                yield Result.ok(new TargetStopOutcome(TargetStopDisposition.ALREADY_STOPPED, disc));
            }
        };
    }

    private Result<TargetStopOutcome, DomainError> killConflictWithConsent(
        String projectName,
        ProcessKey key,
        ProcessTarget target,
        DiscoveryContext ctx,
        Duration gracefulTimeout
    ) {
        DiscoveryResult disc = ctx.discovery();
        if (disc.pid().isEmpty()) {
            return Result.err(DomainError.of(
                "CONFLICT_PID_UNKNOWN",
                "Cannot kill Conflict on service '" + target.name() + "': owning OS PID could not be determined",
                Map.of("service", target.name())
            ));
        }
        long pid = disc.pid().get();
        observer.diagnostic(
            DiagnosticCategory.PROCESS,
            target.name() + ": stopping Conflict PID " + pid + " (graceful timeout " + gracefulTimeout.toSeconds() + "s)"
        );
        Result<Unit, DomainError> stopRes = processRunner.stopTree(pid, gracefulTimeout);
        if (stopRes instanceof Result.Err<Unit, DomainError>(DomainError err)) {
            observer.diagnostic(
                DiagnosticCategory.PROCESS,
                target.name() + ": failed stopping Conflict PID " + pid + " (" + err.message() + ")"
            );
            return Result.err(err);
        }
        if (ctx.managedRecord().isPresent()) {
            Result<Unit, DomainError> cleanRes = stateStore.deleteManagedProcess(projectName, key);
            if (cleanRes instanceof Result.Err<Unit, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            observer.diagnostic(
                DiagnosticCategory.PROCESS,
                target.name() + ": cleaned orphaned Managed record (PID " + ctx.managedRecord().get().pid() + ")"
            );
        }
        observer.diagnostic(
            DiagnosticCategory.PROCESS,
            target.name() + ": stopped Conflict PID " + pid
        );
        observer.onEvent(new ProgressEvent.StatusMessage(
            target.name(),
            "Killed Conflict Process (PID " + pid + ") with explicit consent"
        ));
        return Result.ok(new TargetStopOutcome(TargetStopDisposition.KILLED_CONFLICT, disc));
    }

    Result<Optional<ArtifactInfo>, DomainError> findLatestArtifact(ServiceDefinition service) {
        if (service.artifactGlob().isEmpty()) {
            return Result.ok(Optional.empty());
        }
        String glob = service.artifactGlob().get();
        Result<Optional<ArtifactInfo>, DomainError> res =
            projectFiles.findNewestArtifact(service.workingDir(), glob, service.artifactExclude());
        if (res.isErr()) {
            return res;
        }
        Optional<ArtifactInfo> found = ((Result.Ok<Optional<ArtifactInfo>, DomainError>) res).value();
        if (found.isEmpty() && service.repository().isPresent()) {
            Path repoRoot = service.repository().get().root();
            if (!repoRoot.equals(service.workingDir())) {
                res = projectFiles.findNewestArtifact(repoRoot, glob, service.artifactExclude());
                if (res.isErr()) {
                    return res;
                }
                found = ((Result.Ok<Optional<ArtifactInfo>, DomainError>) res).value();
            }
        }
        found.ifPresent(info -> observer.diagnostic(
            DiagnosticCategory.PROCESS,
            service.name() + ": resolved Artifact " + info.path() + " (mtime=" + info.lastModified() + ")"
        ));
        return res;
    }

    private Result<SpawnedProcess, DomainError> spawnAndRecord(
        String projectName,
        ProcessKey key,
        SpawnRequest spawnRequest,
        Optional<Instant> artifactTimestamp
    ) {
        String label = keyLabel(key);
        procomp.core.diagnostics.DiagnosticCategory diagCategory = key instanceof ProcessKey.Gateway
            ? procomp.core.diagnostics.DiagnosticCategory.GATEWAY
            : procomp.core.diagnostics.DiagnosticCategory.PROCESS;
        Instant spawnStart = clock.now();
        Result<SpawnedProcess, DomainError> spawnRes = processRunner.spawnDetached(spawnRequest);
        long spawnMs = Math.max(0L, Duration.between(spawnStart, clock.now()).toMillis());
        if (spawnRes instanceof Result.Err<SpawnedProcess, DomainError>(DomainError err)) {
            observer.emit(new DiagnosticEvent.CommandExecuted(
                clock.now(),
                observer.runId(),
                diagCategory,
                Optional.of(label),
                CommandKind.WORKLOAD,
                Optional.of(spawnRequest.workingDir().toString()),
                spawnRequest.command(),
                spawnRequest.envDisplay(),
                Optional.of(spawnRequest.stdoutLog().toString()),
                Optional.of(spawnRequest.stderrLog().toString()),
                Optional.empty(),
                Optional.empty(),
                spawnMs,
                Optional.of(err.message())
            ));
            return Result.err(err);
        }
        SpawnedProcess spawned = ((Result.Ok<SpawnedProcess, DomainError>) spawnRes).value();
        observer.emit(new DiagnosticEvent.CommandExecuted(
            clock.now(),
            observer.runId(),
            diagCategory,
            Optional.of(label),
            CommandKind.WORKLOAD,
            Optional.of(spawnRequest.workingDir().toString()),
            spawnRequest.command(),
            spawnRequest.envDisplay(),
            Optional.of(spawnRequest.stdoutLog().toString()),
            Optional.of(spawnRequest.stderrLog().toString()),
            Optional.of(spawned.pid()),
            Optional.empty(),
            spawnMs,
            Optional.empty()
        ));
        ManagedProcessRecord record = new ManagedProcessRecord.Running(
            spawned.pid(),
            spawned.startedAt(),
            spawnRequest.command(),
            artifactTimestamp,
            spawnRequest.stdoutLog(),
            spawnRequest.stderrLog()
        );
        Result<Unit, DomainError> writeRes = stateStore.writeManagedProcess(projectName, key, record);
        if (writeRes instanceof Result.Err<Unit, DomainError>(DomainError err)) {
            // Best-effort rollback so we don't leak an orphaned OS process if persisting the record fails.
            processRunner.stopTree(spawned.pid(), Duration.ofSeconds(2));
            Map<String, String> details = new LinkedHashMap<>(err.details());
            details.put("spawnedPid", Long.toString(spawned.pid()));
            return Result.err(DomainError.of(err.code(), err.message(), details));
        }
        return Result.ok(spawned);
    }

    private Result<Map<String, DiscoveryResult>, DomainError> waitUntilHealthy(
        Duration timeout,
        List<HealthWaitTarget> waitTargets
    ) {
        Map<String, DiscoveryResult> resolved = new LinkedHashMap<>();
        List<HealthWaitTarget> pending = List.copyOf(waitTargets);
        Instant deadline = clock.now().plus(timeout);

        while (!pending.isEmpty()) {
            List<HealthWaitTarget> stillPending = new ArrayList<>();
            for (HealthWaitTarget target : pending) {
                Result<DiscoveryContext, DomainError> discRes = target.discoverer().get();
                if (discRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
                    return Result.err(err);
                }
                DiscoveryContext ctx = ((Result.Ok<DiscoveryContext, DomainError>) discRes).value();
                DiscoveryResult disc = ctx.discovery();

                if (target.expectedOwnership() == Ownership.UNMANAGED
                    && !disc.lifecycle().isLive()) {
                    return Result.err(DomainError.of(
                        "PROCESS_EXITED",
                        "Reused process for " + target.displayLabel() + " exited before becoming HEALTHY",
                        Map.of(target.detailKey(), target.id())
                    ));
                }
                if (disc.lifecycle() == ProcessLifecycleState.CRASHED) {
                    return Result.err(DomainError.of(
                        "PROCESS_CRASHED",
                        target.displayLabel() + " exited unexpectedly while starting"
                            + disc.pid().map(p -> " (PID " + p + ")").orElse("")
                            + ". Check logs: " + ctx.target().stdoutLog() + " / " + ctx.target().stderrLog(),
                        Map.of(
                            target.detailKey(), target.id(),
                            "pid", disc.pid().map(Object::toString).orElse(""),
                            "stdoutLog", ctx.target().stdoutLog().toString(),
                            "stderrLog", ctx.target().stderrLog().toString()
                        )
                    ));
                }
                if (disc.ownership() == Ownership.NONE && disc.lifecycle() == ProcessLifecycleState.STOPPED) {
                    return Result.err(DomainError.of(
                        "PROCESS_EXITED",
                        "Reused process for " + target.displayLabel() + " exited before becoming HEALTHY",
                        Map.of(target.detailKey(), target.id())
                    ));
                }
                if (disc.isHealthy()) {
                    resolved.put(target.id(), disc);
                    observer.onEvent(new ProgressEvent.StatusMessage(target.id(), target.healthyMessage()));
                } else {
                    stillPending.add(target);
                }
            }
            pending = stillPending;
            if (pending.isEmpty()) {
                break;
            }
            if (!clock.now().isBefore(deadline)) {
                String list = pending.stream().map(HealthWaitTarget::id).collect(Collectors.joining(", "));
                String detailKey = pending.size() == 1 ? pending.get(0).detailKey() : "services";
                String subject = pending.size() == 1
                    ? pending.get(0).displayLabel()
                    : "service(s): " + list;
                return Result.err(DomainError.of(
                    "START_TIMEOUT",
                    "Timed out after " + timeout.toSeconds() + "s waiting for " + subject + " to become HEALTHY",
                    Map.of(detailKey, list, "timeoutSeconds", Long.toString(timeout.toSeconds()))
                ));
            }
            if (!clock.sleep(DEFAULT_HEALTH_CHECK_INTERVAL)) {
                String list = pending.stream().map(HealthWaitTarget::id).collect(Collectors.joining(", "));
                return Result.err(DomainError.of(
                    "INTERRUPTED",
                    "Interrupted while waiting for " + list + " to become HEALTHY"
                ));
            }
        }
        return Result.ok(resolved);
    }

    private Result<Unit, DomainError> stopManagedProcess(
        String projectName,
        ProcessKey key,
        Optional<ManagedProcessRecord> managedRecord,
        long pid,
        boolean stopOsTree,
        Duration gracefulTimeout
    ) {
        if (stopOsTree) {
            if (managedRecord.isPresent()) {
                ManagedProcessRecord.Stopping stoppingRecord = managedRecord.get().requestStop(clock.now());
                Result<Unit, DomainError> markRes = stateStore.writeManagedProcess(projectName, key, stoppingRecord);
                if (markRes instanceof Result.Err<Unit, DomainError>(DomainError err)) {
                    return Result.err(err);
                }
            }
            String label = keyLabel(key);
            observer.diagnostic(
                DiagnosticCategory.PROCESS,
                label + ": stopping PID " + pid + " (graceful timeout " + gracefulTimeout.toSeconds() + "s)"
            );
            Result<Unit, DomainError> stopRes = processRunner.stopTree(pid, gracefulTimeout);
            if (stopRes instanceof Result.Err<Unit, DomainError>(DomainError err)) {
                observer.diagnostic(
                    DiagnosticCategory.PROCESS,
                    label + ": failed stopping PID " + pid + " (" + err.message() + ")"
                );
                if (managedRecord.isPresent()) {
                    stateStore.writeManagedProcess(projectName, key, managedRecord.get().abortStop());
                }
                return stopRes;
            }
            observer.diagnostic(
                DiagnosticCategory.PROCESS,
                label + ": stopped PID " + pid
            );
        }
        return stateStore.deleteManagedProcess(projectName, key);
    }

    private HealthCheck checkHealth(ProcessTarget target, boolean listenerConfirmed) {
        if (target.healthEndpoint().isPresent()) {
            URI uri = URI.create(target.healthEndpoint().get());
            Instant checkStart = clock.now();
            Result<HttpResponseData, DomainError> httpRes = httpClient.get(uri, DEFAULT_HEALTH_CHECK_TIMEOUT);
            long elapsedMs = Math.max(0L, Duration.between(checkStart, clock.now()).toMillis());
            return switch (httpRes) {
                case Result.Ok<HttpResponseData, DomainError>(HttpResponseData resp) -> {
                    observer.emit(new DiagnosticEvent.HttpExchange(
                        clock.now(),
                        observer.runId(),
                        procomp.core.diagnostics.DiagnosticCategory.DISCOVERY,
                        Optional.of(target.name()),
                        "GET",
                        uri.toString(),
                        Optional.of(resp.statusCode()),
                        elapsedMs,
                        Optional.empty()
                    ));
                    yield new HealthCheck.HttpResult(resp.statusCode(), "");
                }
                case Result.Err<HttpResponseData, DomainError>(DomainError err) -> {
                    observer.emit(new DiagnosticEvent.HttpExchange(
                        clock.now(),
                        observer.runId(),
                        procomp.core.diagnostics.DiagnosticCategory.DISCOVERY,
                        Optional.of(target.name()),
                        "GET",
                        uri.toString(),
                        Optional.empty(),
                        elapsedMs,
                        Optional.of(err.message())
                    ));
                    yield new HealthCheck.HttpFailure(err.message());
                }
            };
        }
        if (target.port().isPresent()) {
            boolean listening = listenerConfirmed
                || portScanner.isTcpListening(target.port().get(), DEFAULT_HEALTH_CHECK_TIMEOUT);
            observer.diagnostic(
                DiagnosticCategory.DISCOVERY,
                target.name() + ": TCP 127.0.0.1:" + target.port().get() + " -> " + (listening ? "LISTENING" : "CLOSED")
            );
            return new HealthCheck.TcpResult(listening);
        }
        return HealthCheck.None.INSTANCE;
    }

    private static String keyLabel(ProcessKey key) {
        return key instanceof ProcessKey.Service(String name) ? name : "gateway";
    }

    private static DomainError conflictError(List<InspectionReport> conflicts, StartTargetSpec firstSpec) {
        InspectionReport first = conflicts.get(0);
        Map<String, String> details = conflictDetails(first, firstSpec.detailKey());
        if (conflicts.size() > 1) {
            details.put("allConflicts", conflicts.stream().map(InspectionReport::service).collect(Collectors.joining(", ")));
        }

        boolean isGateway = firstSpec.key() instanceof ProcessKey.Gateway;
        StringBuilder msg = new StringBuilder();
        msg.append(isGateway ? "Port conflict on gateway" : "Port conflict on '" + first.service() + "'");
        first.port().ifPresent(p -> msg.append(" (port ").append(p).append(")"));
        first.pid().ifPresent(p -> msg.append(": occupied by PID ").append(p));
        first.commandLine().ifPresent(c -> msg.append(" [").append(c).append("]"));
        if (isGateway) {
            msg.append(". No processes were spawned. Stop the conflicting process or change 'gateway.port' in procomp.json.");
        } else {
            msg.append(". No processes were spawned and Routing Table was not modified. ");
            msg.append("Run Inspection on '").append(first.service())
                .append("' for details, or stop the Conflict Process with explicit consent.");
        }
        return DomainError.of("PORT_CONFLICT", msg.toString(), details);
    }

    private static DomainError stoppingError(List<String> stoppingIds, StartTargetSpec firstSpec, String operation) {
        String list = String.join(", ", stoppingIds);
        String subject = stoppingIds.size() == 1
            ? firstSpec.displayLabel()
            : "service(s): " + list;
        return DomainError.of(
            "PROCESS_STOPPING",
            "Cannot " + operation + " " + subject + ": process is currently STOPPING",
            Map.of(firstSpec.detailKey(), list)
        );
    }

    private static Map<String, String> conflictDetails(InspectionReport first, String targetKeyName) {
        Map<String, String> details = new LinkedHashMap<>();
        details.put(targetKeyName, first.service());
        first.port().ifPresent(p -> details.put("port", Integer.toString(p)));
        first.pid().ifPresent(p -> details.put("pid", Long.toString(p)));
        first.commandLine().ifPresent(c -> details.put("commandLine", c));
        if (!first.parentChain().isEmpty()) {
            String parents = first.parentChain().stream()
                .map(p -> p.pid() + ":" + p.commandLine().or(p::executable).orElse("?"))
                .collect(Collectors.joining(" <- "));
            details.put("parentChain", parents);
        }
        first.healthEndpoint().ifPresent(ep -> details.put("healthEndpoint", ep));
        details.put("healthResponse", first.healthResponse());
        details.put("outLogPath", first.outLogPath().toString());
        details.put("errLogPath", first.errLogPath().toString());
        return details;
    }

    record DiscoveryContext(
        ProcessTarget target,
        Optional<ManagedProcessRecord> managedRecord,
        DiscoveryResult discovery
    ) {}

    record LaunchPlan(SpawnRequest spawnRequest, Optional<Instant> artifactTimestamp) {}

    record StartTargetSpec(
        String id,
        ProcessKey key,
        String detailKey,
        String displayLabel,
        String processNoun,
        String healthyMessage,
        Optional<String> desiredRoute,
        Supplier<Result<DiscoveryContext, DomainError>> discoverer,
        Supplier<Result<LaunchPlan, DomainError>> launchPlanner
    ) {}

    enum TargetStartDisposition {
        SPAWNED,
        REUSED_MANAGED,
        REUSED_UNMANAGED
    }

    record TargetStartOutcome(
        String id,
        TargetStartDisposition disposition,
        DiscoveryResult discovery
    ) {}

    enum TargetRestartDisposition {
        RESTARTED,
        SPAWNED,
        SPARED_UNMANAGED
    }

    record TargetRestartOutcome(
        String id,
        TargetRestartDisposition disposition,
        DiscoveryResult discovery
    ) {}

    enum TargetStopDisposition {
        STOPPED_MANAGED,
        CLEANED_CRASHED,
        SPARED_UNMANAGED,
        SPARED_CONFLICT,
        KILLED_CONFLICT,
        ALREADY_STOPPED
    }

    record TargetStopOutcome(
        TargetStopDisposition disposition,
        DiscoveryResult discovery
    ) {}

    record TargetBatchFailure(String id, DomainError error) {}

    record StartBatchResult(
        List<TargetStartOutcome> outcomes,
        List<TargetBatchFailure> failures
    ) {}

    record RestartBatchResult(
        List<TargetRestartOutcome> outcomes,
        List<TargetBatchFailure> failures
    ) {}

    private record HealthWaitTarget(
        String id,
        String detailKey,
        String displayLabel,
        String healthyMessage,
        Ownership expectedOwnership,
        Supplier<Result<DiscoveryContext, DomainError>> discoverer
    ) {}
}
