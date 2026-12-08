package procomp.shell;

import procomp.core.build.BuildDisplayState;
import procomp.core.build.ObservedBuildRun;
import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.git.GitHooksReport;
import procomp.core.process.DiscoveryResult;
import procomp.core.process.HealthStatus;
import procomp.core.process.HostMemory;
import procomp.core.process.ManagedProcessRecord;
import procomp.core.process.Ownership;
import procomp.core.process.PortSnapshot;
import procomp.core.process.ProcessLifecycleState;
import procomp.core.process.ProcessMemory;
import procomp.core.project.Project;
import procomp.core.project.ServiceDefinition;
import procomp.core.routing.Route;
import procomp.core.routing.RoutingTable;
import procomp.shell.GatewayShell.GatewayStatusReport;
import procomp.shell.ports.Clock;
import procomp.shell.ports.HttpClient;
import procomp.shell.ports.PortScanner;
import procomp.shell.ports.ProcessRunner;
import procomp.shell.ports.ProgressObserver;
import procomp.shell.ports.ProjectFiles;
import procomp.shell.ports.StateStore;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Modality-agnostic orchestrator for read-only unified estate status.
 * Composes {@link RoutingShell}, {@link ProcessShell}, and {@link GatewayShell} strictly inside {@code shell/}.
 */
public final class StatusShell {

    private final RoutingShell routingShell;
    private final ProcessShell processShell;
    private final GatewayShell gatewayShell;
    private final Optional<BuildShell> buildShell;
    private final Optional<GitShell> gitShell;
    private final Optional<GitHooksShell> gitHooksShell;
    private final Clock clock;

    public StatusShell(
        StateStore stateStore,
        ProcessRunner processRunner,
        PortScanner portScanner,
        HttpClient httpClient,
        ProjectFiles projectFiles,
        Clock clock
    ) {
        this(stateStore, processRunner, portScanner, httpClient, projectFiles, clock, ProgressObserver.noop());
    }

    public StatusShell(
        StateStore stateStore,
        ProcessRunner processRunner,
        PortScanner portScanner,
        HttpClient httpClient,
        ProjectFiles projectFiles,
        Clock clock,
        ProgressObserver observer
    ) {
        this(stateStore, processRunner, portScanner, httpClient, projectFiles, clock, observer, Optional.empty());
    }

    public StatusShell(
        StateStore stateStore,
        ProcessRunner processRunner,
        PortScanner portScanner,
        HttpClient httpClient,
        ProjectFiles projectFiles,
        Clock clock,
        ProgressObserver observer,
        Optional<GitShell> gitShell
    ) {
        this(
            new RoutingShell(stateStore),
            new ProcessLifecycle(stateStore, processRunner, portScanner, httpClient, projectFiles, clock, observer),
            new BuildShell(stateStore, processRunner, projectFiles, clock, observer),
            gitShell,
            httpClient,
            projectFiles,
            clock,
            observer,
            Optional.empty()
        );
    }

    public StatusShell(
        StateStore stateStore,
        ProcessRunner processRunner,
        PortScanner portScanner,
        HttpClient httpClient,
        ProjectFiles projectFiles,
        Clock clock,
        ProgressObserver observer,
        Optional<GitShell> gitShell,
        GitHooksShell gitHooksShell
    ) {
        this(
            new RoutingShell(stateStore),
            new ProcessLifecycle(stateStore, processRunner, portScanner, httpClient, projectFiles, clock, observer),
            new BuildShell(stateStore, processRunner, projectFiles, clock, observer),
            gitShell,
            httpClient,
            projectFiles,
            clock,
            observer,
            Optional.of(Objects.requireNonNull(gitHooksShell, "gitHooksShell must not be null"))
        );
    }

    public StatusShell(
        StateStore stateStore,
        ProcessRunner processRunner,
        PortScanner portScanner,
        HttpClient httpClient,
        ProjectFiles projectFiles,
        Clock clock,
        ProgressObserver observer,
        GitHooksShell gitHooksShell
    ) {
        this(stateStore, processRunner, portScanner, httpClient, projectFiles, clock, observer, Optional.empty(), gitHooksShell);
    }

    private StatusShell(
        RoutingShell routingShell,
        ProcessLifecycle lifecycle,
        BuildShell buildShell,
        Optional<GitShell> gitShell,
        HttpClient httpClient,
        ProjectFiles projectFiles,
        Clock clock,
        ProgressObserver observer,
        Optional<GitHooksShell> gitHooksShell
    ) {
        this(
            routingShell,
            new GatewayShell(httpClient, projectFiles, clock, observer, routingShell, lifecycle),
            buildShell,
            gitShell,
            projectFiles,
            lifecycle,
            clock,
            gitHooksShell
        );
    }

    private StatusShell(
        RoutingShell routingShell,
        GatewayShell gatewayShell,
        BuildShell buildShell,
        Optional<GitShell> gitShell,
        ProjectFiles projectFiles,
        ProcessLifecycle lifecycle,
        Clock clock,
        Optional<GitHooksShell> gitHooksShell
    ) {
        this(
            routingShell,
            new ProcessShell(projectFiles, routingShell, gatewayShell, lifecycle),
            gatewayShell,
            Optional.of(buildShell),
            gitShell,
            gitHooksShell,
            clock
        );
    }

    public StatusShell(
        RoutingShell routingShell,
        ProcessShell processShell,
        GatewayShell gatewayShell,
        Clock clock
    ) {
        this(routingShell, processShell, gatewayShell, Optional.empty(), Optional.empty(), Optional.empty(), clock);
    }

    private StatusShell(
        RoutingShell routingShell,
        ProcessShell processShell,
        GatewayShell gatewayShell,
        Optional<BuildShell> buildShell,
        Optional<GitShell> gitShell,
        Optional<GitHooksShell> gitHooksShell,
        Clock clock
    ) {
        this.routingShell = Objects.requireNonNull(routingShell, "routingShell must not be null");
        this.processShell = Objects.requireNonNull(processShell, "processShell must not be null");
        this.gatewayShell = Objects.requireNonNull(gatewayShell, "gatewayShell must not be null");
        this.buildShell = Objects.requireNonNull(buildShell, "buildShell must not be null");
        this.gitShell = Objects.requireNonNull(gitShell, "gitShell must not be null");
        this.gitHooksShell = Objects.requireNonNull(gitHooksShell, "gitHooksShell must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public enum StatusScope {
        ALL,
        LOCAL
    }

    /**
     * Collects a read-only snapshot of the Project's Routing Table, per-Service Process Discovery,
     * and Gateway status/drift (cleanly representing an unconfigured Gateway without error).
     */
    public Result<EstateStatus, DomainError> status(Project project) {
        return status(project, StatusScope.ALL);
    }

    /**
     * Collects a read-only snapshot scoped to either {@link StatusScope#ALL} Services or only
     * {@link StatusScope#LOCAL}-routed Services (skipping Discovery/Git work for REMOTE Services).
     */
    public Result<EstateStatus, DomainError> status(Project project, StatusScope scope) {
        return status(project, scope, true);
    }

    /**
     * Collects a read-only snapshot scoped to {@code scope}, optionally skipping local Git
     * Repository observation ({@code includeGit = false}) for fast Process/Gateway Discovery refreshes.
     */
    public Result<EstateStatus, DomainError> status(Project project, StatusScope scope, boolean includeGit) {
        Objects.requireNonNull(project, "project must not be null");
        Objects.requireNonNull(scope, "scope must not be null");

        Result<RoutingTable, DomainError> routingRes = routingShell.showRoutes(project);
        if (routingRes instanceof Result.Err<RoutingTable, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        RoutingTable routing = ((Result.Ok<RoutingTable, DomainError>) routingRes).value();

        List<ServiceDefinition> allServices = List.copyOf(project.services().values());
        List<ServiceDefinition> serviceList;
        if (scope == StatusScope.LOCAL) {
            List<ServiceDefinition> localOnly = new ArrayList<>();
            for (ServiceDefinition svc : allServices) {
                if (routing.routeOf(svc.name()).orElse(Route.REMOTE) == Route.LOCAL) {
                    localOnly.add(svc);
                }
            }
            serviceList = List.copyOf(localOnly);
        } else {
            serviceList = allServices;
        }

        // Causal snapshot ordering: read Managed Process records (Services + Gateway) BEFORE scanning OS ports,
        // and only scan ports for targets with no managed record, preventing stop-vs-status CONFLICT races.
        Result<Map<String, Optional<ManagedProcessRecord>>, DomainError> managedRes =
            processShell.readManagedServiceRecords(project);
        if (managedRes.isErr()) {
            return managedRes.castError();
        }
        Map<String, Optional<ManagedProcessRecord>> managedRecords =
            ((Result.Ok<Map<String, Optional<ManagedProcessRecord>>, DomainError>) managedRes).value();

        Optional<ManagedProcessRecord> managedGatewayRecord = Optional.empty();
        if (project.gateway().isPresent()) {
            Result<Optional<ManagedProcessRecord>, DomainError> gwRecRes = gatewayShell.readManagedRecord(project);
            if (gwRecRes.isErr()) {
                return gwRecRes.castError();
            }
            managedGatewayRecord = ((Result.Ok<Optional<ManagedProcessRecord>, DomainError>) gwRecRes).value();
        }

        List<ServiceDefinition> portScanServices = new ArrayList<>();
        for (ServiceDefinition service : serviceList) {
            if (processShell.needsPortScan(managedRecords.getOrDefault(service.name(), Optional.empty()))) {
                portScanServices.add(service);
            }
        }
        Optional<Integer> portScanGatewayPort =
            project.gateway().isPresent() && processShell.needsPortScan(managedGatewayRecord)
                ? Optional.of(project.gateway().get().port())
                : Optional.empty();

        List<procomp.core.project.RepositoryRef> scopedRepos;
        if (!includeGit) {
            scopedRepos = List.of();
        } else if (scope == StatusScope.LOCAL) {
            java.util.Set<java.nio.file.Path> seenRoots = new java.util.LinkedHashSet<>();
            List<procomp.core.project.RepositoryRef> localRepos = new ArrayList<>();
            for (ServiceDefinition svc : serviceList) {
                if (svc.repository().isPresent() && seenRoots.add(svc.repository().get().root())) {
                    localRepos.add(svc.repository().get());
                }
            }
            scopedRepos = List.copyOf(localRepos);
        } else {
            scopedRepos = project.repositories();
        }

        // Overlap independent OS/Git/GitHooks snapshots concurrently on virtual threads
        PortSnapshot portSnapshot;
        Map<Long, ProcessMemory> memorySnapshot;
        Optional<HostMemory> hostMemory;
        Map<java.nio.file.Path, GitShell.RepositoryStatusRow> repoSnapshot;
        Optional<GitHooksReport> gitHooksReport = Optional.empty();
        try (ExecutorService snapExec = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Result<PortSnapshot, DomainError>> portFuture =
                snapExec.submit(() -> processShell.snapshotServicePorts(project, portScanServices, portScanGatewayPort));
            Future<Map<Long, ProcessMemory>> memoryFuture =
                snapExec.submit(processShell::snapshotProcessMemory);
            Future<Optional<HostMemory>> hostMemoryFuture =
                snapExec.submit(processShell::snapshotHostMemory);
            Optional<Future<Result<Map<java.nio.file.Path, GitShell.RepositoryStatusRow>, DomainError>>> repoFuture =
                includeGit
                    ? gitShell.map(gs -> snapExec.submit(() -> gs.snapshotRepositories(project, scopedRepos)))
                    : Optional.empty();
            Optional<Future<Result<GitHooksReport, DomainError>>> gitHooksFuture =
                gitHooksShell.isPresent() && project.git().flatMap(g -> g.hooks()).isPresent()
                    ? Optional.of(snapExec.submit(() -> gitHooksShell.get().statusForEstate(project)))
                    : Optional.empty();

            Result<PortSnapshot, DomainError> portSnapRes = portFuture.get();
            if (portSnapRes.isErr()) {
                return portSnapRes.castError();
            }
            portSnapshot = ((Result.Ok<PortSnapshot, DomainError>) portSnapRes).value();
            memorySnapshot = memoryFuture.get();
            hostMemory = hostMemoryFuture.get();
            if (repoFuture.isPresent()) {
                Result<Map<java.nio.file.Path, GitShell.RepositoryStatusRow>, DomainError> repoSnapRes =
                    repoFuture.get().get();
                if (repoSnapRes.isErr()) {
                    return repoSnapRes.castError();
                }
                repoSnapshot = ((Result.Ok<Map<java.nio.file.Path, GitShell.RepositoryStatusRow>, DomainError>) repoSnapRes).value();
            } else {
                repoSnapshot = Map.of();
            }
            if (gitHooksFuture.isPresent()) {
                Result<GitHooksReport, DomainError> hooksRes = gitHooksFuture.get().get();
                if (hooksRes instanceof Result.Err<GitHooksReport, DomainError>(DomainError err)) {
                    return Result.err(err);
                }
                gitHooksReport = Optional.of(((Result.Ok<GitHooksReport, DomainError>) hooksRes).value());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.err(DomainError.of("STATUS_INTERRUPTED", "Interrupted while collecting snapshots"));
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            return Result.err(DomainError.of(
                "STATUS_ERROR",
                "Failed to collect snapshots: " + (cause != null ? cause.getMessage() : e.getMessage())
            ));
        }
        final Map<java.nio.file.Path, GitShell.RepositoryStatusRow> finalRepoSnapshot = repoSnapshot;
        final Optional<ManagedProcessRecord> finalManagedGatewayRecord = managedGatewayRecord;
        final PortSnapshot finalPortSnapshot = portSnapshot;
        final Map<Long, ProcessMemory> finalMemorySnapshot = memorySnapshot;

        Instant now = clock.now();
        List<ServiceStatusRow> rows = new ArrayList<>(serviceList.size());
        GatewaySummary gatewaySummary = GatewaySummary.notConfigured();
        boolean hasGateway = project.gateway().isPresent();
        int totalTasks = serviceList.size() + (hasGateway ? 1 : 0);
        if (totalTasks <= 1) {
            for (ServiceDefinition service : serviceList) {
                Optional<ManagedProcessRecord> managedRecord =
                    managedRecords.getOrDefault(service.name(), Optional.empty());
                Result<ServiceStatusRow, DomainError> rowRes =
                    discoverServiceRow(project, service, routing, managedRecord, finalPortSnapshot, finalMemorySnapshot, finalRepoSnapshot, now);
                if (rowRes.isErr()) {
                    return rowRes.castError();
                }
                rows.add(((Result.Ok<ServiceStatusRow, DomainError>) rowRes).value());
            }
            if (hasGateway) {
                Result<GatewayStatusReport, DomainError> gwRes =
                    gatewayShell.statusWithMemory(project, routing, finalMemorySnapshot, finalManagedGatewayRecord, finalPortSnapshot);
                if (gwRes instanceof Result.Err<GatewayStatusReport, DomainError>(DomainError err)) {
                    return Result.err(err);
                }
                gatewaySummary = GatewaySummary.of(((Result.Ok<GatewayStatusReport, DomainError>) gwRes).value());
            }
        } else {
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<Result<ServiceStatusRow, DomainError>>> futures = new ArrayList<>(serviceList.size());
                for (ServiceDefinition service : serviceList) {
                    Optional<ManagedProcessRecord> managedRecord =
                        managedRecords.getOrDefault(service.name(), Optional.empty());
                    futures.add(executor.submit(() ->
                        discoverServiceRow(project, service, routing, managedRecord, finalPortSnapshot, finalMemorySnapshot, finalRepoSnapshot, now)
                    ));
                }
                Optional<Future<Result<GatewayStatusReport, DomainError>>> gatewayFuture = hasGateway
                    ? Optional.of(executor.submit(() ->
                        gatewayShell.statusWithMemory(project, routing, finalMemorySnapshot, finalManagedGatewayRecord, finalPortSnapshot)))
                    : Optional.empty();

                for (Future<Result<ServiceStatusRow, DomainError>> future : futures) {
                    Result<ServiceStatusRow, DomainError> rowRes = future.get();
                    if (rowRes.isErr()) {
                        return rowRes.castError();
                    }
                    rows.add(((Result.Ok<ServiceStatusRow, DomainError>) rowRes).value());
                }
                if (gatewayFuture.isPresent()) {
                    Result<GatewayStatusReport, DomainError> gwRes = gatewayFuture.get().get();
                    if (gwRes instanceof Result.Err<GatewayStatusReport, DomainError>(DomainError err)) {
                        return Result.err(err);
                    }
                    gatewaySummary = GatewaySummary.of(((Result.Ok<GatewayStatusReport, DomainError>) gwRes).value());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Result.err(DomainError.of("STATUS_INTERRUPTED", "Interrupted while collecting service status"));
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                if (cause instanceof Error err) {
                    throw err;
                }
                return Result.err(DomainError.of(
                    "STATUS_ERROR",
                    "Failed to collect service status: " + (cause != null ? cause.getMessage() : e.getMessage())
                ));
            }
        }

        Optional<ProcompProcessMemory> procompMemory = resolveProcompMemory(finalMemorySnapshot);

        return Result.ok(new EstateStatus(project.name(), gatewaySummary, rows, gitHooksReport, procompMemory, hostMemory));
    }

    private Optional<ProcompProcessMemory> resolveProcompMemory(Map<Long, ProcessMemory> memorySnapshot) {
        Optional<Long> selfPid = processShell.currentPid();
        if (selfPid.isEmpty()) {
            return Optional.empty();
        }
        long pid = selfPid.get();
        ProcessMemory mem = memorySnapshot.get(pid);
        if (mem == null || mem.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ProcompProcessMemory(pid, mem.rssBytes(), mem.privateBytes()));
    }

    private Result<ServiceStatusRow, DomainError> discoverServiceRow(
        Project project,
        ServiceDefinition service,
        RoutingTable routing,
        Optional<ManagedProcessRecord> managedRecord,
        PortSnapshot portSnapshot,
        Map<Long, ProcessMemory> memorySnapshot,
        Map<java.nio.file.Path, GitShell.RepositoryStatusRow> repoSnapshot,
        Instant now
    ) {
        Result<DiscoveryResult, DomainError> discRes =
            processShell.discoverService(project, service.name(), managedRecord, portSnapshot);
        if (discRes.isErr()) {
            return discRes.castError();
        }
        DiscoveryResult disc = ((Result.Ok<DiscoveryResult, DomainError>) discRes).value();
        Route route = routing.routeOf(service.name()).orElse(Route.REMOTE);
        Optional<String> healthNote = disc.healthResponse().isBlank()
            ? Optional.empty()
            : Optional.of(disc.healthResponse());

        ObservedBuildRun buildRun;
        if (buildShell.isPresent()) {
            Result<ObservedBuildRun, DomainError> bRes = buildShell.get().inspectBuild(project, service);
            if (bRes.isErr()) {
                return bRes.castError();
            }
            buildRun = ((Result.Ok<ObservedBuildRun, DomainError>) bRes).value();
        } else {
            BuildDisplayState fallback = service.buildConfig().isPresent()
                ? BuildDisplayState.NOT_BUILT
                : BuildDisplayState.NO_BUILDER;
            buildRun = new ObservedBuildRun(fallback, Optional.empty(), Optional.empty());
        }

        ProcessMemory memory = processShell.resolveProcessMemory(disc, memorySnapshot);
        Optional<String> repositoryName = service.repository().map(procomp.core.project.RepositoryRef::name);
        Optional<GitShell.RepositoryStatusRow> gitRow = service.repository()
            .map(ref -> repoSnapshot.get(ref.root()));

        return Result.ok(new ServiceStatusRow(
            service.name(),
            route,
            disc.ownership(),
            disc.provenance(),
            disc.lifecycle(),
            disc.health(),
            service.port(),
            disc.pid(),
            disc.startedAt(),
            disc.uptime(now),
            memory.rssBytes(),
            memory.privateBytes(),
            disc.stale(),
            disc.healthEndpoint(),
            healthNote,
            buildRun,
            repositoryName,
            gitRow
        ));
    }

    public record ProcompProcessMemory(
        long pid,
        Optional<Long> rssBytes,
        Optional<Long> privateBytes
    ) {
        public ProcompProcessMemory {
            if (pid <= 0L) {
                throw new IllegalArgumentException("pid must be positive: " + pid);
            }
            Objects.requireNonNull(rssBytes, "rssBytes must not be null");
            Objects.requireNonNull(privateBytes, "privateBytes must not be null");
        }
    }

    public record EstateStatus(
        String project,
        GatewaySummary gateway,
        List<ServiceStatusRow> services,
        Optional<GitHooksReport> gitHooks,
        Optional<ProcompProcessMemory> procompMemory,
        Optional<HostMemory> hostMemory
    ) {
        public EstateStatus(
            String project,
            GatewaySummary gateway,
            List<ServiceStatusRow> services
        ) {
            this(project, gateway, services, Optional.empty(), Optional.empty(), Optional.empty());
        }

        public EstateStatus(
            String project,
            GatewaySummary gateway,
            List<ServiceStatusRow> services,
            Optional<GitHooksReport> gitHooks
        ) {
            this(project, gateway, services, gitHooks, Optional.empty(), Optional.empty());
        }

        public EstateStatus {
            if (project == null || project.isBlank()) {
                throw new IllegalArgumentException("project must be non-blank");
            }
            Objects.requireNonNull(gateway, "gateway must not be null");
            services = List.copyOf(services);
            Objects.requireNonNull(gitHooks, "gitHooks must not be null");
            Objects.requireNonNull(procompMemory, "procompMemory must not be null");
            Objects.requireNonNull(hostMemory, "hostMemory must not be null");
        }

        /**
         * Sum of observed RSS bytes across all running Services ({@code Managed}, {@code Unmanaged},
         * {@code Conflict}), the {@code Gateway}, and {@code procomp} itself, or empty when none reports RSS.
         */
        public Optional<Long> totalRssBytes() {
            long total = 0L;
            boolean any = false;
            for (ServiceStatusRow row : services) {
                if (row.rssBytes().isPresent()) {
                    total += row.rssBytes().get();
                    any = true;
                }
            }
            if (gateway.report().isPresent() && gateway.report().get().rssBytes().isPresent()) {
                total += gateway.report().get().rssBytes().get();
                any = true;
            }
            if (procompMemory.isPresent() && procompMemory.get().rssBytes().isPresent()) {
                total += procompMemory.get().rssBytes().get();
                any = true;
            }
            return any ? Optional.of(total) : Optional.empty();
        }

        /**
         * Sum of observed Private/Committed bytes across all running Services, the {@code Gateway},
         * and {@code procomp} itself, or empty when none reports Private Bytes.
         */
        public Optional<Long> totalPrivateBytes() {
            long total = 0L;
            boolean any = false;
            for (ServiceStatusRow row : services) {
                if (row.privateBytes().isPresent()) {
                    total += row.privateBytes().get();
                    any = true;
                }
            }
            if (gateway.report().isPresent() && gateway.report().get().privateBytes().isPresent()) {
                total += gateway.report().get().privateBytes().get();
                any = true;
            }
            if (procompMemory.isPresent() && procompMemory.get().privateBytes().isPresent()) {
                total += procompMemory.get().privateBytes().get();
                any = true;
            }
            return any ? Optional.of(total) : Optional.empty();
        }
    }

    public record GatewaySummary(Optional<GatewayStatusReport> report) {
        public GatewaySummary {
            Objects.requireNonNull(report, "report must not be null");
        }

        public static GatewaySummary notConfigured() {
            return new GatewaySummary(Optional.empty());
        }

        public static GatewaySummary of(GatewayStatusReport report) {
            return new GatewaySummary(Optional.of(Objects.requireNonNull(report, "report must not be null")));
        }

        public boolean configured() {
            return report.isPresent();
        }
    }

    public record ServiceStatusRow(
        String service,
        Route route,
        Ownership ownership,
        Optional<String> provenance,
        ProcessLifecycleState lifecycle,
        Optional<HealthStatus> health,
        Optional<Integer> port,
        Optional<Long> pid,
        Optional<Instant> startedAt,
        Optional<Duration> uptime,
        Optional<Long> rssBytes,
        Optional<Long> privateBytes,
        boolean stale,
        Optional<String> healthEndpoint,
        Optional<String> healthNote,
        ObservedBuildRun build,
        Optional<String> repository,
        Optional<GitShell.RepositoryStatusRow> git
    ) {
        public ServiceStatusRow(
            String service,
            Route route,
            Ownership ownership,
            Optional<String> provenance,
            ProcessLifecycleState lifecycle,
            Optional<HealthStatus> health,
            Optional<Integer> port,
            Optional<Long> pid,
            Optional<Instant> startedAt,
            Optional<Duration> uptime,
            boolean stale,
            Optional<String> healthEndpoint,
            Optional<String> healthNote
        ) {
            this(
                service, route, ownership, provenance, lifecycle, health, port, pid, startedAt, uptime, Optional.empty(), Optional.empty(), stale,
                healthEndpoint, healthNote,
                new ObservedBuildRun(BuildDisplayState.NO_BUILDER, Optional.empty(), Optional.empty()),
                Optional.empty(),
                Optional.empty()
            );
        }

        public ServiceStatusRow(
            String service,
            Route route,
            Ownership ownership,
            Optional<String> provenance,
            ProcessLifecycleState lifecycle,
            Optional<HealthStatus> health,
            Optional<Integer> port,
            Optional<Long> pid,
            Optional<Instant> startedAt,
            Optional<Duration> uptime,
            boolean stale,
            Optional<String> healthEndpoint,
            Optional<String> healthNote,
            ObservedBuildRun build
        ) {
            this(
                service, route, ownership, provenance, lifecycle, health, port, pid, startedAt, uptime, Optional.empty(), Optional.empty(), stale,
                healthEndpoint, healthNote, build, Optional.empty(), Optional.empty()
            );
        }

        public ServiceStatusRow(
            String service,
            Route route,
            Ownership ownership,
            Optional<String> provenance,
            ProcessLifecycleState lifecycle,
            Optional<HealthStatus> health,
            Optional<Integer> port,
            Optional<Long> pid,
            Optional<Instant> startedAt,
            Optional<Duration> uptime,
            Optional<Long> rssBytes,
            boolean stale,
            Optional<String> healthEndpoint,
            Optional<String> healthNote,
            ObservedBuildRun build,
            Optional<GitShell.RepositoryStatusRow> git
        ) {
            this(
                service, route, ownership, provenance, lifecycle, health, port, pid, startedAt, uptime, rssBytes, Optional.empty(), stale,
                healthEndpoint, healthNote, build, git.map(g -> g.repository().name()), git
            );
        }

        public ServiceStatusRow(
            String service,
            Route route,
            Ownership ownership,
            Optional<String> provenance,
            ProcessLifecycleState lifecycle,
            Optional<HealthStatus> health,
            Optional<Integer> port,
            Optional<Long> pid,
            Optional<Instant> startedAt,
            Optional<Duration> uptime,
            Optional<Long> rssBytes,
            Optional<Long> privateBytes,
            boolean stale,
            Optional<String> healthEndpoint,
            Optional<String> healthNote,
            ObservedBuildRun build,
            Optional<GitShell.RepositoryStatusRow> git
        ) {
            this(
                service, route, ownership, provenance, lifecycle, health, port, pid, startedAt, uptime, rssBytes, privateBytes, stale,
                healthEndpoint, healthNote, build, git.map(g -> g.repository().name()), git
            );
        }

        public ServiceStatusRow {
            if (service == null || service.isBlank()) {
                throw new IllegalArgumentException("service must be non-blank");
            }
            Objects.requireNonNull(route, "route must not be null");
            Objects.requireNonNull(ownership, "ownership must not be null");
            Objects.requireNonNull(provenance, "provenance must not be null");
            Objects.requireNonNull(lifecycle, "lifecycle must not be null");
            Objects.requireNonNull(health, "health must not be null");
            if ((lifecycle == ProcessLifecycleState.RUNNING) != health.isPresent()) {
                throw new IllegalArgumentException(
                    "health must be present iff lifecycle is RUNNING (got lifecycle=" + lifecycle + ", health=" + health + ")"
                );
            }
            Objects.requireNonNull(port, "port must not be null");
            Objects.requireNonNull(pid, "pid must not be null");
            Objects.requireNonNull(startedAt, "startedAt must not be null");
            Objects.requireNonNull(uptime, "uptime must not be null");
            Objects.requireNonNull(rssBytes, "rssBytes must not be null");
            Objects.requireNonNull(privateBytes, "privateBytes must not be null");
            Objects.requireNonNull(healthEndpoint, "healthEndpoint must not be null");
            Objects.requireNonNull(healthNote, "healthNote must not be null");
            Objects.requireNonNull(build, "build must not be null");
            Objects.requireNonNull(repository, "repository must not be null");
            Objects.requireNonNull(git, "git must not be null");
        }
    }
}
