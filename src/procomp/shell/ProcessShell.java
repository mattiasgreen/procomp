package procomp.shell;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.process.DiagnosticCommandAdvisor;
import procomp.core.process.DiscoveryResult;
import procomp.core.process.GcTargetResult;
import procomp.core.process.GcTargetResult.TargetKind;
import procomp.core.process.HealthState;
import procomp.core.process.HostMemory;
import procomp.core.process.InspectionReport;
import procomp.core.process.ManagedProcessRecord;
import procomp.core.process.ObservedProcess;
import procomp.core.process.Ownership;
import procomp.core.process.PortSnapshot;
import procomp.core.process.ProcessMemory;
import procomp.core.process.ProcessPlanner;
import procomp.core.process.ProcessState;
import procomp.core.project.Project;
import procomp.core.project.ProjectResolver;
import procomp.core.project.ServiceDefinition;
import procomp.core.routing.Route;
import procomp.core.routing.RoutingTable;
import procomp.shell.ProcessLifecycle.DiscoveryContext;
import procomp.shell.ProcessLifecycle.LaunchPlan;
import procomp.shell.ProcessLifecycle.RestartBatchResult;
import procomp.shell.ProcessLifecycle.StartBatchResult;
import procomp.shell.ProcessLifecycle.StartTargetSpec;
import procomp.shell.ProcessLifecycle.TargetRestartOutcome;
import procomp.shell.ProcessLifecycle.TargetStartOutcome;
import procomp.shell.ProcessLifecycle.TargetStopOutcome;
import procomp.shell.ports.Clock;
import procomp.shell.ports.HttpClient;
import procomp.shell.ports.PortScanner;
import procomp.shell.ports.ProcessKey;
import procomp.shell.ports.ProcessRunner;
import procomp.shell.ports.ProcessRunner.SpawnRequest;
import procomp.shell.ports.ProgressObserver;
import procomp.shell.ports.ProjectFiles;
import procomp.shell.ports.ProjectFiles.ArtifactInfo;
import procomp.shell.ports.StateStore;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Modality-agnostic orchestrator for read-only Service Discovery, Inspection, and Process lifecycle.
 * Composes across {@code process} and {@code routing} domains strictly inside the shell layer.
 */
public final class ProcessShell {

    public static final Duration DEFAULT_HEALTH_CHECK_TIMEOUT = ProcessLifecycle.DEFAULT_HEALTH_CHECK_TIMEOUT;
    public static final Duration DEFAULT_HEALTH_CHECK_INTERVAL = ProcessLifecycle.DEFAULT_HEALTH_CHECK_INTERVAL;

    private final ProjectFiles projectFiles;
    private final RoutingShell routingShell;
    private final GatewayShell gatewayShell;
    private final ProcessLifecycle lifecycle;

    public ProcessShell(
        StateStore stateStore,
        ProcessRunner processRunner,
        PortScanner portScanner,
        HttpClient httpClient,
        ProjectFiles projectFiles,
        Clock clock,
        ProgressObserver observer
    ) {
        this(
            projectFiles,
            new RoutingShell(stateStore),
            new ProcessLifecycle(stateStore, processRunner, portScanner, httpClient, projectFiles, clock, observer),
            httpClient,
            clock,
            observer
        );
    }

    private ProcessShell(
        ProjectFiles projectFiles,
        RoutingShell routingShell,
        ProcessLifecycle lifecycle,
        HttpClient httpClient,
        Clock clock,
        ProgressObserver observer
    ) {
        this(
            projectFiles,
            routingShell,
            new GatewayShell(httpClient, projectFiles, clock, observer, routingShell, lifecycle),
            lifecycle
        );
    }

    ProcessShell(
        ProjectFiles projectFiles,
        RoutingShell routingShell,
        GatewayShell gatewayShell,
        ProcessLifecycle lifecycle
    ) {
        this.projectFiles = Objects.requireNonNull(projectFiles, "projectFiles must not be null");
        this.routingShell = Objects.requireNonNull(routingShell, "routingShell must not be null");
        this.gatewayShell = Objects.requireNonNull(gatewayShell, "gatewayShell must not be null");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle must not be null");
    }

    Result<Map<String, Optional<ManagedProcessRecord>>, DomainError> readManagedServiceRecords(Project project) {
        Objects.requireNonNull(project, "project must not be null");
        Map<String, Optional<ManagedProcessRecord>> records = new java.util.LinkedHashMap<>();
        for (ServiceDefinition service : project.services().values()) {
            Result<Optional<ManagedProcessRecord>, DomainError> res =
                lifecycle.readManagedServiceRecord(project.name(), service.name());
            if (res.isErr()) {
                return res.castError();
            }
            records.put(service.name(), ((Result.Ok<Optional<ManagedProcessRecord>, DomainError>) res).value());
        }
        return Result.ok(records);
    }

    boolean needsPortScan(Optional<ManagedProcessRecord> managedRecord) {
        return lifecycle.needsPortScan(managedRecord);
    }

    Result<PortSnapshot, DomainError> snapshotServicePorts(
        Project project,
        List<ServiceDefinition> services
    ) {
        return snapshotServicePorts(project, services, Optional.empty());
    }

    Result<PortSnapshot, DomainError> snapshotServicePorts(
        Project project,
        List<ServiceDefinition> services,
        Optional<Integer> extraPort
    ) {
        Objects.requireNonNull(project, "project must not be null");
        Objects.requireNonNull(services, "services must not be null");
        Objects.requireNonNull(extraPort, "extraPort must not be null");
        Set<Integer> ports = new LinkedHashSet<>();
        for (ServiceDefinition service : services) {
            service.port().ifPresent(ports::add);
        }
        extraPort.ifPresent(ports::add);
        if (ports.isEmpty()) {
            return Result.ok(PortSnapshot.NONE);
        }
        return lifecycle.snapshotPorts(ports);
    }

    Map<Long, Long> snapshotRssBytes() {
        return lifecycle.snapshotRssBytes();
    }

    Optional<Long> resolveRssBytes(DiscoveryResult discovery, Map<Long, Long> rssSnapshot) {
        return lifecycle.resolveRssBytes(discovery, rssSnapshot);
    }

    Map<Long, ProcessMemory> snapshotProcessMemory() {
        return lifecycle.snapshotProcessMemory();
    }

    ProcessMemory resolveProcessMemory(DiscoveryResult discovery, Map<Long, ProcessMemory> memorySnapshot) {
        return lifecycle.resolveProcessMemory(discovery, memorySnapshot);
    }

    Optional<HostMemory> snapshotHostMemory() {
        return lifecycle.snapshotHostMemory();
    }

    Optional<Long> currentPid() {
        return lifecycle.currentPid();
    }

    /**
     * Performs read-only Discovery for a named Service without modifying any state or killing processes.
     */
    public Result<DiscoveryResult, DomainError> discoverService(Project project, String serviceName) {
        Objects.requireNonNull(project, "project must not be null");
        Optional<ServiceDefinition> svcOpt = requireService(project, serviceName);
        if (svcOpt.isEmpty()) {
            return Result.err(unknownServiceError(project, serviceName));
        }
        return lifecycle.discoverService(project.name(), svcOpt.get()).map(DiscoveryContext::discovery);
    }

    Result<DiscoveryResult, DomainError> discoverService(
        Project project,
        String serviceName,
        Optional<ManagedProcessRecord> preReadManagedRecord,
        PortSnapshot portSnapshot
    ) {
        Objects.requireNonNull(project, "project must not be null");
        Optional<ServiceDefinition> svcOpt = requireService(project, serviceName);
        if (svcOpt.isEmpty()) {
            return Result.err(unknownServiceError(project, serviceName));
        }
        return lifecycle.discoverService(project.name(), svcOpt.get(), preReadManagedRecord, portSnapshot)
            .map(DiscoveryContext::discovery);
    }

    /**
     * Performs deep read-only Inspection for a named Service, composing Discovery with Routing Table desired Route.
     */
    public Result<InspectionReport, DomainError> inspect(Project project, String serviceName) {
        Objects.requireNonNull(project, "project must not be null");
        Optional<ServiceDefinition> svcOpt = requireService(project, serviceName);
        if (svcOpt.isEmpty()) {
            return Result.err(unknownServiceError(project, serviceName));
        }
        ServiceDefinition service = svcOpt.get();

        Result<RoutingTable, DomainError> routingRes = routingShell.showRoutes(project);
        if (routingRes instanceof Result.Err<RoutingTable, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        RoutingTable routing = ((Result.Ok<RoutingTable, DomainError>) routingRes).value();
        Optional<String> desiredRoute = routing.routeOf(service.name()).map(Route::name);

        Optional<String> liveGatewayRoute = Optional.empty();
        if (project.gateway().isPresent()) {
            Result<GatewayShell.GatewayStatusReport, DomainError> gwStatusRes =
                gatewayShell.statusWithMemory(project, routing, Map.of());
            if (gwStatusRes instanceof Result.Err<GatewayShell.GatewayStatusReport, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            GatewayShell.GatewayStatusReport gwStatus =
                ((Result.Ok<GatewayShell.GatewayStatusReport, DomainError>) gwStatusRes).value();
            liveGatewayRoute = Optional.ofNullable(gwStatus.drift().liveRoutes().get(service.name()));
        }

        Optional<String> resolvedLiveGatewayRoute = liveGatewayRoute;
        return lifecycle.discoverService(project.name(), service)
            .map(ctx -> lifecycle.inspect(ctx, desiredRoute, resolvedLiveGatewayRoute));
    }

    /**
     * Runs pre-start Discovery, spawns missing/crashed Services detached, reuses Managed/Unmanaged Processes,
     * fails fast with Inspection details on Conflict, and waits for HEALTHY unless detached.
     */
    public Result<StartResult, DomainError> start(Project project, StartRequest request) {
        Objects.requireNonNull(project, "project must not be null");
        Objects.requireNonNull(request, "request must not be null");

        Result<procomp.core.common.Unit, DomainError> valid = TargetScope.validateSelectors(
            "start", request.serviceNames(), request.all(), request.profile(), false
        );
        if (valid.isErr()) {
            return valid.castError();
        }

        Result<RoutingTable, DomainError> routingRes = routingShell.showRoutes(project);
        if (routingRes instanceof Result.Err<RoutingTable, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        RoutingTable routing = ((Result.Ok<RoutingTable, DomainError>) routingRes).value();

        boolean explicitTargets = !request.serviceNames().isEmpty() || request.all() || request.profile().isPresent();
        Result<List<ServiceDefinition>, DomainError> targetsRes = resolveStartTargets(project, routing, request);
        if (targetsRes instanceof Result.Err<List<ServiceDefinition>, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        List<ServiceDefinition> targets = ((Result.Ok<List<ServiceDefinition>, DomainError>) targetsRes).value();
        String scopeDesc = TargetScope.describeScope(
            project, routing, request.serviceNames(), request.all(), request.profile(), targets.size(), "services"
        );
        if (targets.isEmpty()) {
            return Result.ok(new StartResult(explicitTargets, request.detach(), List.of(), List.of(), scopeDesc));
        }

        List<StartTargetSpec> specs = new ArrayList<>(targets.size());
        for (ServiceDefinition svc : targets) {
            specs.add(new StartTargetSpec(
                svc.name(),
                ProcessKey.service(svc.name()),
                "service",
                "Service '" + svc.name() + "'",
                "Process",
                "Service is HEALTHY",
                routing.routeOf(svc.name()).map(Route::name),
                () -> lifecycle.discoverService(project.name(), svc),
                () -> prepareLaunchPlan(project.name(), svc)
            ));
        }

        Result<StartBatchResult, DomainError> startRes =
            lifecycle.startTargetsBatch(project.name(), specs, request.detach(), request.timeout(), request.jobs());
        if (startRes instanceof Result.Err<StartBatchResult, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        StartBatchResult batch = ((Result.Ok<StartBatchResult, DomainError>) startRes).value();
        List<StartServiceOutcome> outcomes = new ArrayList<>(batch.outcomes().size());
        for (TargetStartOutcome raw : batch.outcomes()) {
            StartDisposition disp = switch (raw.disposition()) {
                case SPAWNED -> StartDisposition.SPAWNED;
                case REUSED_MANAGED -> StartDisposition.REUSED_MANAGED;
                case REUSED_UNMANAGED -> StartDisposition.REUSED_UNMANAGED;
            };
            Route route = routing.routeOf(raw.id()).orElse(Route.REMOTE);
            outcomes.add(new StartServiceOutcome(raw.id(), disp, raw.discovery(), route));
        }
        List<TargetFailure> failures = batch.failures().stream()
            .map(f -> new TargetFailure(f.id(), f.error()))
            .toList();
        if (targets.size() == 1 && !failures.isEmpty() && outcomes.isEmpty()) {
            return Result.err(failures.get(0).error());
        }
        return Result.ok(new StartResult(explicitTargets, request.detach(), outcomes, failures, scopeDesc));
    }

    /**
     * Restarts Managed Service Processes (with preflight conflict/stopping/launch-plan validation before stopping).
     * Bare restart targets currently running Managed Services only; explicit/profile restart starts Stopped/CRASHED services,
     * spares Unmanaged services, and fails fast on Conflict or STOPPING services.
     * Never mutates the Routing Table or Gateway.
     */
    public Result<RestartResult, DomainError> restart(Project project, RestartRequest request) {
        Objects.requireNonNull(project, "project must not be null");
        Objects.requireNonNull(request, "request must not be null");

        Result<procomp.core.common.Unit, DomainError> valid = TargetScope.validateSelectors(
            "restart", request.serviceNames(), request.all(), request.profile(), true
        );
        if (valid.isErr()) {
            return valid.castError();
        }

        Result<RoutingTable, DomainError> routingRes = routingShell.showRoutes(project);
        if (routingRes instanceof Result.Err<RoutingTable, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        RoutingTable routing = ((Result.Ok<RoutingTable, DomainError>) routingRes).value();

        boolean explicitTargets = !request.serviceNames().isEmpty() || request.profile().isPresent();
        List<ServiceDefinition> targets;
        if (request.profile().isPresent()) {
            Result<List<ServiceDefinition>, DomainError> profRes =
                TargetScope.resolveProfileServices(project, request.profile().get());
            if (profRes.isErr()) {
                return profRes.castError();
            }
            targets = ((Result.Ok<List<ServiceDefinition>, DomainError>) profRes).value();
        } else if (!request.serviceNames().isEmpty()) {
            Result<List<ServiceDefinition>, DomainError> targetsRes = resolveStopTargets(project, request.serviceNames());
            if (targetsRes instanceof Result.Err<List<ServiceDefinition>, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            targets = ((Result.Ok<List<ServiceDefinition>, DomainError>) targetsRes).value();
        } else {
            Result<List<ServiceDefinition>, DomainError> runningRes = resolveRunningManagedTargets(project);
            if (runningRes instanceof Result.Err<List<ServiceDefinition>, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            targets = ((Result.Ok<List<ServiceDefinition>, DomainError>) runningRes).value();
        }

        String scopeDesc = request.profile().isPresent()
            ? "Profile '" + request.profile().get() + "' (" + targets.size() + " services)"
            : !request.serviceNames().isEmpty()
                ? "Explicit selection (" + targets.size() + " services)"
                : "Running Managed services (" + targets.size() + " services)";

        if (targets.isEmpty()) {
            return Result.ok(new RestartResult(explicitTargets, request.detach(), List.of(), List.of(), scopeDesc));
        }

        List<StartTargetSpec> specs = new ArrayList<>(targets.size());
        for (ServiceDefinition svc : targets) {
            specs.add(new StartTargetSpec(
                svc.name(),
                ProcessKey.service(svc.name()),
                "service",
                "Service '" + svc.name() + "'",
                "Process",
                "Service is HEALTHY",
                routing.routeOf(svc.name()).map(Route::name),
                () -> lifecycle.discoverService(project.name(), svc),
                () -> prepareLaunchPlan(project.name(), svc)
            ));
        }

        Result<RestartBatchResult, DomainError> restartRes = lifecycle.restartTargetsBatch(
            project.name(),
            specs,
            request.detach(),
            request.timeout(),
            request.gracefulTimeout(),
            request.jobs()
        );
        if (restartRes instanceof Result.Err<RestartBatchResult, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        RestartBatchResult batch = ((Result.Ok<RestartBatchResult, DomainError>) restartRes).value();
        List<RestartServiceOutcome> outcomes = new ArrayList<>(batch.outcomes().size());
        for (TargetRestartOutcome raw : batch.outcomes()) {
            RestartDisposition disp = switch (raw.disposition()) {
                case RESTARTED -> RestartDisposition.RESTARTED;
                case SPAWNED -> RestartDisposition.SPAWNED;
                case SPARED_UNMANAGED -> RestartDisposition.SPARED_UNMANAGED;
            };
            Route route = routing.routeOf(raw.id()).orElse(Route.REMOTE);
            outcomes.add(new RestartServiceOutcome(raw.id(), disp, raw.discovery(), route));
        }
        List<TargetFailure> failures = batch.failures().stream()
            .map(f -> new TargetFailure(f.id(), f.error()))
            .toList();
        if (targets.size() == 1 && !failures.isEmpty() && outcomes.isEmpty()) {
            return Result.err(failures.get(0).error());
        }
        return Result.ok(new RestartResult(explicitTargets, request.detach(), outcomes, failures, scopeDesc));
    }

    private Result<List<ServiceDefinition>, DomainError> resolveRunningManagedTargets(Project project) {
        List<ServiceDefinition> running = new ArrayList<>();
        for (ServiceDefinition svc : project.services().values()) {
            Result<Optional<ManagedProcessRecord>, DomainError> recRes =
                lifecycle.readManagedServiceRecord(project.name(), svc.name());
            if (recRes instanceof Result.Err<Optional<ManagedProcessRecord>, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            Optional<ManagedProcessRecord> recOpt = ((Result.Ok<Optional<ManagedProcessRecord>, DomainError>) recRes).value();
            if (recOpt.isEmpty()) {
                continue;
            }
            Result<DiscoveryContext, DomainError> discRes =
                lifecycle.discoverService(project.name(), svc, recOpt, PortSnapshot.NONE);
            if (discRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            ProcessState state = ((Result.Ok<DiscoveryContext, DomainError>) discRes).value().discovery().state();
            if (ProcessPlanner.isBareRestartTarget(state)) {
                running.add(svc);
            }
        }
        return Result.ok(running);
    }

    /**
     * Stops Managed Service Processes (and cleans CRASHED records), spares Unmanaged Processes,
     * kills Conflicts only with explicit target + {@code killConflict} consent, and spares Managed Gateway unless {@code all} is true.
     */
    public Result<StopResult, DomainError> stop(Project project, StopRequest request) {
        Objects.requireNonNull(project, "project must not be null");
        Objects.requireNonNull(request, "request must not be null");

        if (request.killConflict() && request.serviceNames().isEmpty()) {
            return Result.err(DomainError.of(
                "INVALID_STOP_OPTIONS",
                "Killing a Conflict Process requires one or more explicit target Services",
                Map.of("reason", "killConflictRequiresExplicitService")
            ));
        }

        Result<procomp.core.common.Unit, DomainError> valid = TargetScope.validateSelectors(
            "stop", request.serviceNames(), request.all(), request.profile(), true
        );
        if (valid.isErr()) {
            return valid.castError();
        }

        List<ServiceDefinition> targets;
        if (request.profile().isPresent()) {
            Result<List<ServiceDefinition>, DomainError> profRes =
                TargetScope.resolveProfileServices(project, request.profile().get());
            if (profRes.isErr()) {
                return profRes.castError();
            }
            targets = ((Result.Ok<List<ServiceDefinition>, DomainError>) profRes).value();
        } else {
            Result<List<ServiceDefinition>, DomainError> targetsRes = resolveStopTargets(project, request.serviceNames());
            if (targetsRes instanceof Result.Err<List<ServiceDefinition>, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            targets = ((Result.Ok<List<ServiceDefinition>, DomainError>) targetsRes).value();
        }

        String scopeDesc = request.profile().isPresent()
            ? "Profile '" + request.profile().get() + "' (" + targets.size() + " services)"
            : !request.serviceNames().isEmpty()
                ? "Explicit selection (" + targets.size() + " services)"
                : request.all()
                    ? "All Managed services + Gateway (" + targets.size() + " services)"
                    : "All Managed services (" + targets.size() + " services)";

        // Causal snapshot ordering: read Managed records first, then single batch port snapshot for
        // targets without a live Managed process (unmanaged or orphaned dead Managed records).
        Result<Map<String, Optional<ManagedProcessRecord>>, DomainError> managedRes =
            readManagedServiceRecords(project);
        if (managedRes.isErr()) {
            return managedRes.castError();
        }
        Map<String, Optional<ManagedProcessRecord>> managedRecords =
            ((Result.Ok<Map<String, Optional<ManagedProcessRecord>>, DomainError>) managedRes).value();

        List<ServiceDefinition> portScanTargets = new ArrayList<>();
        for (ServiceDefinition svc : targets) {
            if (lifecycle.needsPortScan(managedRecords.getOrDefault(svc.name(), Optional.empty()))) {
                portScanTargets.add(svc);
            }
        }
        Result<PortSnapshot, DomainError> portSnapRes = snapshotServicePorts(project, portScanTargets);
        if (portSnapRes.isErr()) {
            return portSnapRes.castError();
        }
        PortSnapshot portSnapshot =
            ((Result.Ok<PortSnapshot, DomainError>) portSnapRes).value();

        List<Result<StopServiceOutcome, TargetFailure>> rawStopResults;
        try {
            rawStopResults = ParallelBatch.run(targets, request.jobs(), svc -> {
                Optional<ManagedProcessRecord> preRead = managedRecords.getOrDefault(svc.name(), Optional.empty());
                Result<TargetStopOutcome, DomainError> stopRes = lifecycle.stopServiceWithSnapshot(
                    project.name(),
                    svc,
                    preRead,
                    portSnapshot,
                    request.killConflict(),
                    request.gracefulTimeout()
                );
                if (stopRes instanceof Result.Err<TargetStopOutcome, DomainError>(DomainError err)) {
                    return Result.err(new TargetFailure(svc.name(), err));
                }
                TargetStopOutcome outcome = ((Result.Ok<TargetStopOutcome, DomainError>) stopRes).value();
                DiscoveryResult disc = outcome.discovery();
                StopDisposition disp = switch (outcome.disposition()) {
                    case STOPPED_MANAGED -> StopDisposition.STOPPED_MANAGED;
                    case CLEANED_CRASHED -> StopDisposition.CLEANED_CRASHED;
                    case SPARED_UNMANAGED -> StopDisposition.SPARED_UNMANAGED;
                    case SPARED_CONFLICT -> StopDisposition.SPARED_CONFLICT;
                    case KILLED_CONFLICT -> StopDisposition.KILLED_CONFLICT;
                    case ALREADY_STOPPED -> StopDisposition.ALREADY_STOPPED;
                };
                return Result.ok(new StopServiceOutcome(
                    svc.name(),
                    disp,
                    disp == StopDisposition.ALREADY_STOPPED ? Optional.empty() : disc.pid(),
                    disp == StopDisposition.ALREADY_STOPPED ? Optional.empty() : disc.provenance()
                ));
            });
        } catch (ParallelBatch.BatchInterruptedException e) {
            return Result.err(DomainError.of("INTERRUPTED", "Interrupted while stopping services"));
        }

        List<StopServiceOutcome> outcomes = new ArrayList<>();
        List<TargetFailure> failures = new ArrayList<>();
        for (Result<StopServiceOutcome, TargetFailure> item : rawStopResults) {
            switch (item) {
                case Result.Ok<StopServiceOutcome, TargetFailure>(StopServiceOutcome ok) -> outcomes.add(ok);
                case Result.Err<StopServiceOutcome, TargetFailure>(TargetFailure fail) -> failures.add(fail);
            }
        }
        if (targets.size() == 1 && !failures.isEmpty() && outcomes.isEmpty() && !request.all()) {
            return Result.err(failures.get(0).error());
        }

        if (request.all()) {
            Result<TargetStopOutcome, DomainError> gwStopRes =
                lifecycle.stopGateway(project.name(), project.gateway(), request.gracefulTimeout());
            if (gwStopRes instanceof Result.Err<TargetStopOutcome, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            TargetStopOutcome gwStop = ((Result.Ok<TargetStopOutcome, DomainError>) gwStopRes).value();
            GatewayStopOutcome gwOutcome = switch (gwStop.disposition()) {
                case STOPPED_MANAGED -> GatewayStopOutcome.STOPPED_MANAGED;
                case CLEANED_CRASHED -> GatewayStopOutcome.CLEANED_CRASHED;
                case SPARED_UNMANAGED, SPARED_CONFLICT -> GatewayStopOutcome.SPARED_NON_MANAGED;
                case ALREADY_STOPPED -> GatewayStopOutcome.NOT_RUNNING;
                case KILLED_CONFLICT -> throw new IllegalStateException("Gateway conflict kill is never requested");
            };
            Optional<Long> gwPid = gwOutcome == GatewayStopOutcome.NOT_RUNNING
                ? Optional.empty()
                : gwStop.discovery().pid();
            return Result.ok(new StopResult(outcomes, gwOutcome, gwPid, failures, scopeDesc));
        }

        Result<DiscoveryContext, DomainError> gwDiscRes =
            lifecycle.discoverGateway(project.name(), project.gateway());
        if (gwDiscRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        DiscoveryResult gwDisc = ((Result.Ok<DiscoveryContext, DomainError>) gwDiscRes).value().discovery();
        if (gwDisc.ownership() != Ownership.NONE && gwDisc.health() != HealthState.CRASHED) {
            return Result.ok(new StopResult(outcomes, GatewayStopOutcome.LEFT_RUNNING, gwDisc.pid(), failures, scopeDesc));
        }
        return Result.ok(new StopResult(outcomes, GatewayStopOutcome.NOT_RUNNING, Optional.empty(), failures, scopeDesc));
    }

    private Result<List<ServiceDefinition>, DomainError> resolveStartTargets(
        Project project,
        RoutingTable routing,
        StartRequest request
    ) {
        if (request.profile().isPresent()) {
            return TargetScope.resolveProfileServices(project, request.profile().get());
        }
        if (request.all()) {
            return Result.ok(List.copyOf(project.services().values()));
        }
        if (request.serviceNames().isEmpty()) {
            List<ServiceDefinition> local = new ArrayList<>();
            for (String svcName : routing.localServices()) {
                project.service(svcName).ifPresent(local::add);
            }
            return Result.ok(local);
        }
        return resolveExplicitTargets(project, request.serviceNames());
    }

    private Result<List<ServiceDefinition>, DomainError> resolveStopTargets(Project project, List<String> requestedNames) {
        if (requestedNames.isEmpty()) {
            return Result.ok(List.copyOf(project.services().values()));
        }
        return resolveExplicitTargets(project, requestedNames);
    }

    private Result<List<ServiceDefinition>, DomainError> resolveExplicitTargets(
        Project project,
        List<String> requestedNames
    ) {
        Set<String> deduped = new LinkedHashSet<>();
        List<ServiceDefinition> targets = new ArrayList<>(requestedNames.size());
        for (String name : requestedNames) {
            Optional<ServiceDefinition> svc = requireService(project, name);
            if (svc.isEmpty()) {
                return Result.err(unknownServiceError(project, name));
            }
            if (deduped.add(name)) {
                targets.add(svc.get());
            }
        }
        return Result.ok(targets);
    }

    private Result<LaunchPlan, DomainError> prepareLaunchPlan(String projectName, ServiceDefinition service) {
        if (service.repository().isPresent()) {
            Path repoRoot = service.repository().get().root();
            if (!projectFiles.directoryExists(repoRoot)) {
                return Result.err(DomainError.of(
                    "REPOSITORY_NOT_FOUND",
                    "Local Repository directory for service '" + service.name() + "' does not exist: " + repoRoot,
                    Map.of("service", service.name(), "repository", repoRoot.toString())
                ));
            }
        }
        if (!projectFiles.directoryExists(service.workingDir())) {
            return Result.err(DomainError.of(
                "WORKING_DIR_NOT_FOUND",
                "Working directory for service '" + service.name() + "' does not exist: " + service.workingDir(),
                Map.of("service", service.name(), "workingDir", service.workingDir().toString())
            ));
        }
        Result<Optional<ArtifactInfo>, DomainError> artRes = lifecycle.findLatestArtifact(service);
        if (artRes instanceof Result.Err<Optional<ArtifactInfo>, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        Optional<ArtifactInfo> artifact = ((Result.Ok<Optional<ArtifactInfo>, DomainError>) artRes).value();
        Result<List<String>, DomainError> cmdRes =
            ProjectResolver.resolveServiceCommand(service, artifact.map(ArtifactInfo::path));
        if (cmdRes instanceof Result.Err<List<String>, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        List<String> resolvedCmd = ((Result.Ok<List<String>, DomainError>) cmdRes).value();
        Path stdoutLog = lifecycle.logPath(projectName, ProcessKey.service(service.name()), false);
        Path stderrLog = lifecycle.logPath(projectName, ProcessKey.service(service.name()), true);
        SpawnRequest spawnReq = new SpawnRequest(
            resolvedCmd,
            service.workingDir(),
            service.env().asMap(),
            service.env().displayValues(),
            stdoutLog,
            stderrLog
        );
        return Result.ok(new LaunchPlan(spawnReq, artifact.map(ArtifactInfo::lastModified)));
    }

    private static Optional<ServiceDefinition> requireService(Project project, String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            return Optional.empty();
        }
        return project.service(serviceName);
    }

    private static DomainError unknownServiceError(Project project, String serviceName) {
        String display = serviceName == null ? "null" : serviceName;
        return DomainError.of(
            "UNKNOWN_SERVICE",
            "Unknown service '" + display + "' in project '" + project.name() + "'",
            Map.of("service", display, "project", project.name())
        );
    }

    public record TargetFailure(String service, DomainError error) {
        public TargetFailure {
            if (service == null || service.isBlank()) {
                throw new IllegalArgumentException("service must be non-blank");
            }
            Objects.requireNonNull(error, "error must not be null");
        }
    }

    public record StartRequest(
        List<String> serviceNames,
        boolean all,
        Optional<String> profile,
        boolean detach,
        Duration timeout,
        int jobs
    ) {
        public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
        public static final int DEFAULT_JOBS = ProcessLifecycle.DEFAULT_START_CONCURRENCY;

        public StartRequest(List<String> serviceNames, boolean detach, Duration timeout) {
            this(serviceNames, false, Optional.empty(), detach, timeout, DEFAULT_JOBS);
        }

        public StartRequest {
            serviceNames = serviceNames == null ? List.of() : List.copyOf(serviceNames);
            Objects.requireNonNull(profile, "profile must not be null");
            Objects.requireNonNull(timeout, "timeout must not be null");
            if (timeout.isNegative()) {
                throw new IllegalArgumentException("timeout must not be negative");
            }
            if (jobs < 1) {
                throw new IllegalArgumentException("jobs must be >= 1: " + jobs);
            }
        }
    }

    public enum StartDisposition {
        SPAWNED,
        REUSED_MANAGED,
        REUSED_UNMANAGED
    }

    public record StartServiceOutcome(
        String service,
        StartDisposition disposition,
        DiscoveryResult discovery,
        Route desiredRoute
    ) {
        public StartServiceOutcome {
            if (service == null || service.isBlank()) {
                throw new IllegalArgumentException("service must be non-blank");
            }
            Objects.requireNonNull(disposition, "disposition must not be null");
            Objects.requireNonNull(discovery, "discovery must not be null");
            Objects.requireNonNull(desiredRoute, "desiredRoute must not be null");
        }
    }

    public record StartResult(
        boolean explicitTargets,
        boolean detached,
        List<StartServiceOutcome> outcomes,
        List<TargetFailure> failures,
        String scopeDescription
    ) {
        public StartResult(boolean explicitTargets, boolean detached, List<StartServiceOutcome> outcomes) {
            this(explicitTargets, detached, outcomes, List.of(), "");
        }

        public StartResult {
            outcomes = List.copyOf(outcomes);
            failures = List.copyOf(failures);
            Objects.requireNonNull(scopeDescription, "scopeDescription must not be null");
        }

        public boolean hasFailures() {
            return !failures.isEmpty();
        }
    }

    public record RestartRequest(
        List<String> serviceNames,
        boolean all,
        Optional<String> profile,
        boolean detach,
        Duration timeout,
        Duration gracefulTimeout,
        int jobs
    ) {
        public static final Duration DEFAULT_TIMEOUT = StartRequest.DEFAULT_TIMEOUT;
        public static final Duration DEFAULT_GRACEFUL_TIMEOUT = StopRequest.DEFAULT_GRACEFUL_TIMEOUT;
        public static final int DEFAULT_JOBS = ProcessLifecycle.DEFAULT_START_CONCURRENCY;

        public RestartRequest(List<String> serviceNames, boolean detach, Duration timeout) {
            this(serviceNames, false, Optional.empty(), detach, timeout, DEFAULT_GRACEFUL_TIMEOUT, DEFAULT_JOBS);
        }

        public RestartRequest(
            List<String> serviceNames,
            boolean detach,
            Duration timeout,
            Duration gracefulTimeout
        ) {
            this(serviceNames, false, Optional.empty(), detach, timeout, gracefulTimeout, DEFAULT_JOBS);
        }

        public RestartRequest {
            serviceNames = serviceNames == null ? List.of() : List.copyOf(serviceNames);
            Objects.requireNonNull(profile, "profile must not be null");
            Objects.requireNonNull(timeout, "timeout must not be null");
            Objects.requireNonNull(gracefulTimeout, "gracefulTimeout must not be null");
            if (timeout.isNegative()) {
                throw new IllegalArgumentException("timeout must not be negative");
            }
            if (gracefulTimeout.isNegative()) {
                throw new IllegalArgumentException("gracefulTimeout must not be negative");
            }
            if (jobs < 1) {
                throw new IllegalArgumentException("jobs must be >= 1: " + jobs);
            }
        }
    }

    public enum RestartDisposition {
        RESTARTED,
        SPAWNED,
        SPARED_UNMANAGED
    }

    public record RestartServiceOutcome(
        String service,
        RestartDisposition disposition,
        DiscoveryResult discovery,
        Route desiredRoute
    ) {
        public RestartServiceOutcome {
            if (service == null || service.isBlank()) {
                throw new IllegalArgumentException("service must be non-blank");
            }
            Objects.requireNonNull(disposition, "disposition must not be null");
            Objects.requireNonNull(discovery, "discovery must not be null");
            Objects.requireNonNull(desiredRoute, "desiredRoute must not be null");
        }
    }

    public record RestartResult(
        boolean explicitTargets,
        boolean detached,
        List<RestartServiceOutcome> outcomes,
        List<TargetFailure> failures,
        String scopeDescription
    ) {
        public RestartResult(boolean explicitTargets, boolean detached, List<RestartServiceOutcome> outcomes) {
            this(explicitTargets, detached, outcomes, List.of(), "");
        }

        public RestartResult {
            outcomes = List.copyOf(outcomes);
            failures = List.copyOf(failures);
            Objects.requireNonNull(scopeDescription, "scopeDescription must not be null");
        }

        public boolean hasFailures() {
            return !failures.isEmpty();
        }
    }

    public record StopRequest(
        List<String> serviceNames,
        boolean all,
        Optional<String> profile,
        boolean killConflict,
        Duration gracefulTimeout,
        int jobs
    ) {
        public static final Duration DEFAULT_GRACEFUL_TIMEOUT = Duration.ofSeconds(10);
        public static final int DEFAULT_JOBS = ProcessLifecycle.DEFAULT_STOP_CONCURRENCY;

        public StopRequest(
            List<String> serviceNames,
            boolean all,
            boolean killConflict,
            Duration gracefulTimeout
        ) {
            this(serviceNames, all, Optional.empty(), killConflict, gracefulTimeout, DEFAULT_JOBS);
        }

        public StopRequest {
            serviceNames = serviceNames == null ? List.of() : List.copyOf(serviceNames);
            Objects.requireNonNull(profile, "profile must not be null");
            Objects.requireNonNull(gracefulTimeout, "gracefulTimeout must not be null");
            if (gracefulTimeout.isNegative()) {
                throw new IllegalArgumentException("gracefulTimeout must not be negative");
            }
            if (jobs < 1) {
                throw new IllegalArgumentException("jobs must be >= 1: " + jobs);
            }
        }
    }

    public enum StopDisposition {
        STOPPED_MANAGED,
        CLEANED_CRASHED,
        SPARED_UNMANAGED,
        SPARED_CONFLICT,
        KILLED_CONFLICT,
        ALREADY_STOPPED
    }

    public record StopServiceOutcome(
        String service,
        StopDisposition disposition,
        Optional<Long> pid,
        Optional<String> provenance
    ) {
        public StopServiceOutcome {
            if (service == null || service.isBlank()) {
                throw new IllegalArgumentException("service must be non-blank");
            }
            Objects.requireNonNull(disposition, "disposition must not be null");
            Objects.requireNonNull(pid, "pid must not be null");
            Objects.requireNonNull(provenance, "provenance must not be null");
        }
    }

    public enum GatewayStopOutcome {
        LEFT_RUNNING,
        STOPPED_MANAGED,
        CLEANED_CRASHED,
        SPARED_NON_MANAGED,
        NOT_RUNNING
    }

    public record StopResult(
        List<StopServiceOutcome> outcomes,
        GatewayStopOutcome gatewayOutcome,
        Optional<Long> gatewayPid,
        List<TargetFailure> failures,
        String scopeDescription
    ) {
        public StopResult(
            List<StopServiceOutcome> outcomes,
            GatewayStopOutcome gatewayOutcome,
            Optional<Long> gatewayPid
        ) {
            this(outcomes, gatewayOutcome, gatewayPid, List.of(), "");
        }

        public StopResult {
            outcomes = List.copyOf(outcomes);
            Objects.requireNonNull(gatewayOutcome, "gatewayOutcome must not be null");
            Objects.requireNonNull(gatewayPid, "gatewayPid must not be null");
            failures = List.copyOf(failures);
            Objects.requireNonNull(scopeDescription, "scopeDescription must not be null");
        }

        public boolean hasFailures() {
            return !failures.isEmpty();
        }
    }

    public static final Duration DEFAULT_GC_TIMEOUT = Duration.ofSeconds(10);

    public record GcRequest(List<String> services, Duration timeout) {
        public GcRequest(List<String> services) {
            this(services, DEFAULT_GC_TIMEOUT);
        }

        public GcRequest {
            services = List.copyOf(Objects.requireNonNull(services, "services must not be null"));
            Objects.requireNonNull(timeout, "timeout must not be null");
            if (timeout.isNegative() || timeout.isZero()) {
                throw new IllegalArgumentException("timeout must be positive");
            }
        }
    }

    public record GcResult(String project, List<GcTargetResult> results) {
        public GcResult {
            if (project == null || project.isBlank()) {
                throw new IllegalArgumentException("project must be non-blank");
            }
            results = List.copyOf(Objects.requireNonNull(results, "results must not be null"));
        }

        public int ranCount() {
            int count = 0;
            for (GcTargetResult r : results) {
                if (r.disposition() == GcTargetResult.Disposition.RAN) {
                    count++;
                }
            }
            return count;
        }

        public int skippedCount() {
            int count = 0;
            for (GcTargetResult r : results) {
                if (r.disposition() == GcTargetResult.Disposition.SKIPPED_NOT_RUNNING
                    || r.disposition() == GcTargetResult.Disposition.SKIPPED_NON_JVM) {
                    count++;
                }
            }
            return count;
        }

        public int failedCount() {
            int count = 0;
            for (GcTargetResult r : results) {
                if (r.disposition() == GcTargetResult.Disposition.FAILED) {
                    count++;
                }
            }
            return count;
        }
    }

    /**
     * Runs {@code jcmd <pid> GC.run} concurrently on live JVM targets.
     * When {@code request.services()} is empty ({@code LOCAL} scope), targets all {@code LOCAL}-routed
     * Services plus the Gateway (if configured) and {@code procomp} itself.
     * When explicit service names are provided, targets only those Services.
     */
    public Result<GcResult, DomainError> gc(Project project, GcRequest request) {
        Objects.requireNonNull(project, "project must not be null");
        Objects.requireNonNull(request, "request must not be null");

        boolean includeEstateExtras = request.services().isEmpty();
        List<ServiceDefinition> targetServices;
        if (includeEstateExtras) {
            Result<RoutingTable, DomainError> routingRes = routingShell.showRoutes(project);
            if (routingRes instanceof Result.Err<RoutingTable, DomainError>(DomainError err)) {
                return Result.err(err);
            }
            RoutingTable routing = ((Result.Ok<RoutingTable, DomainError>) routingRes).value();
            List<ServiceDefinition> local = new ArrayList<>();
            for (ServiceDefinition svc : project.services().values()) {
                if (routing.routeOf(svc.name()).orElse(Route.REMOTE) == Route.LOCAL) {
                    local.add(svc);
                }
            }
            targetServices = List.copyOf(local);
        } else {
            Set<String> seen = new LinkedHashSet<>();
            List<ServiceDefinition> resolved = new ArrayList<>(request.services().size());
            for (String svcName : request.services()) {
                Optional<ServiceDefinition> svcOpt = requireService(project, svcName);
                if (svcOpt.isEmpty()) {
                    return Result.err(unknownServiceError(project, svcName));
                }
                if (seen.add(svcName)) {
                    resolved.add(svcOpt.get());
                }
            }
            targetServices = List.copyOf(resolved);
        }

        List<GcTargetResult> outcomes = new ArrayList<>();
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            List<java.util.concurrent.Future<GcTargetResult>> futures = new ArrayList<>();
            for (ServiceDefinition svc : targetServices) {
                futures.add(executor.submit(() -> runGcForService(project, svc, request.timeout())));
            }
            if (includeEstateExtras && project.gateway().isPresent()) {
                var gatewayDef = project.gateway().get();
                futures.add(executor.submit(() -> runGcForGateway(project, gatewayDef, request.timeout())));
            }
            if (includeEstateExtras) {
                futures.add(executor.submit(() -> runGcForProcomp(request.timeout())));
            }
            for (var future : futures) {
                outcomes.add(future.get());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.err(DomainError.of("GC_INTERRUPTED", "Interrupted while running JVM GC"));
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            return Result.err(DomainError.of(
                "GC_ERROR",
                "Failed while running JVM GC: " + (cause != null ? cause.getMessage() : e.getMessage())
            ));
        }

        return Result.ok(new GcResult(project.name(), outcomes));
    }

    private GcTargetResult runGcForService(Project project, ServiceDefinition service, Duration timeout) {
        Result<DiscoveryContext, DomainError> discRes = lifecycle.discoverService(project.name(), service);
        if (discRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
            return new GcTargetResult(
                service.name(),
                TargetKind.SERVICE,
                GcTargetResult.Disposition.FAILED,
                Optional.empty(),
                Optional.of(err.message())
            );
        }
        DiscoveryResult disc = ((Result.Ok<DiscoveryContext, DomainError>) discRes).value().discovery();
        return runGcForDiscovery(service.name(), TargetKind.SERVICE, disc, timeout);
    }

    private GcTargetResult runGcForGateway(
        Project project,
        procomp.core.project.GatewayDefinition gateway,
        Duration timeout
    ) {
        Result<DiscoveryContext, DomainError> discRes = lifecycle.discoverGateway(project.name(), gateway);
        if (discRes instanceof Result.Err<DiscoveryContext, DomainError>(DomainError err)) {
            return new GcTargetResult(
                "gateway",
                TargetKind.GATEWAY,
                GcTargetResult.Disposition.FAILED,
                Optional.empty(),
                Optional.of(err.message())
            );
        }
        DiscoveryResult disc = ((Result.Ok<DiscoveryContext, DomainError>) discRes).value().discovery();
        return runGcForDiscovery("gateway", TargetKind.GATEWAY, disc, timeout);
    }

    private GcTargetResult runGcForDiscovery(
        String targetName,
        TargetKind kind,
        DiscoveryResult disc,
        Duration timeout
    ) {
        if (!disc.health().isLive() || disc.pid().isEmpty()) {
            return GcTargetResult.skippedNotRunning(targetName, kind);
        }
        long pid = disc.pid().get();
        Optional<ObservedProcess> procOpt = disc.process();
        if (procOpt.isPresent() && !DiagnosticCommandAdvisor.isJvmProcess(procOpt.get())) {
            return GcTargetResult.skippedNonJvm(targetName, kind, pid);
        }
        Result<String, DomainError> gcRes = lifecycle.runJvmGc(pid, timeout);
        if (gcRes instanceof Result.Err<String, DomainError>(DomainError err)) {
            return GcTargetResult.failed(targetName, kind, pid, err.message());
        }
        return GcTargetResult.ran(targetName, kind, pid);
    }

    private GcTargetResult runGcForProcomp(Duration timeout) {
        Optional<Long> pidOpt = lifecycle.currentPid();
        if (pidOpt.isEmpty()) {
            return GcTargetResult.skippedNotRunning("procomp", TargetKind.PROCOMP);
        }
        long pid = pidOpt.get();
        Result<String, DomainError> gcRes = lifecycle.runJvmGc(pid, timeout);
        if (gcRes instanceof Result.Err<String, DomainError>(DomainError err)) {
            return GcTargetResult.failed("procomp", TargetKind.PROCOMP, pid, err.message());
        }
        return GcTargetResult.ran("procomp", TargetKind.PROCOMP, pid);
    }
}
