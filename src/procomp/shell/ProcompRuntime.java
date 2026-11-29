package procomp.shell;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.shell.ports.Clock;
import procomp.shell.ports.ConfigSource;
import procomp.shell.ports.DiagnosticStore;
import procomp.shell.ports.GitHooksStore;
import procomp.shell.ports.GitRepositoryReader;
import procomp.shell.ports.HttpClient;
import procomp.shell.ports.PortScanner;
import procomp.shell.ports.ProcessRunner;
import procomp.shell.ports.ProgressObserver;
import procomp.shell.ports.ProjectFiles;
import procomp.shell.ports.StateStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Modality-neutral backend runtime holding configured {@code procomp.shell.ports}
 * and thread-safe lazy factories for each narrow {@code procomp.shell} use-case orchestrator.
 */
public final class ProcompRuntime {

    private final Optional<ConfigSource> configSource;
    private final Optional<StateStore> stateStore;
    private final Optional<ProcessRunner> processRunner;
    private final Optional<PortScanner> portScanner;
    private final Optional<HttpClient> httpClient;
    private final Optional<ProjectFiles> projectFiles;
    private final Optional<GitHooksStore> gitHooksStore;
    private final Optional<GitRepositoryReader> gitRepositoryReader;
    private final Optional<Clock> clock;
    private final DiagnosticStore diagnosticStore;
    private final ProgressObserver observer;
    private final OperationCoordinator coordinator;

    private Optional<ProjectLoader> projectLoader = Optional.empty();
    private Optional<ProfileConfigShell> profileConfigShell = Optional.empty();
    private Optional<RoutingShell> routingShell = Optional.empty();
    private Optional<LogsShell> logsShell = Optional.empty();
    private Optional<BuildShell> buildShell = Optional.empty();
    private Optional<GitShell> gitShell = Optional.empty();
    private Optional<ProcessShell> processShell = Optional.empty();
    private Optional<GatewayShell> gatewayShell = Optional.empty();
    private Optional<GitHooksShell> gitHooksShell = Optional.empty();
    private Optional<StatusShell> statusShell = Optional.empty();
    private Optional<DiagnosticShell> diagnosticShell = Optional.empty();

    private ProcompRuntime(
        Optional<ConfigSource> configSource,
        Optional<StateStore> stateStore,
        Optional<ProcessRunner> processRunner,
        Optional<PortScanner> portScanner,
        Optional<HttpClient> httpClient,
        Optional<ProjectFiles> projectFiles,
        Optional<GitHooksStore> gitHooksStore,
        Optional<GitRepositoryReader> gitRepositoryReader,
        Optional<Clock> clock,
        DiagnosticStore diagnosticStore,
        ProgressObserver observer,
        OperationCoordinator coordinator
    ) {
        this.configSource = configSource;
        this.stateStore = stateStore;
        this.processRunner = processRunner;
        this.portScanner = portScanner;
        this.httpClient = httpClient;
        this.projectFiles = projectFiles;
        this.gitHooksStore = gitHooksStore;
        this.gitRepositoryReader = gitRepositoryReader;
        this.clock = clock;
        this.diagnosticStore = Objects.requireNonNull(diagnosticStore, "diagnosticStore must not be null");
        this.observer = Objects.requireNonNull(observer, "observer must not be null");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator must not be null");
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Returns a new {@code ProcompRuntime} sharing the same configured ports and {@link OperationCoordinator}
     * with a different {@link ProgressObserver} (e.g., for per-request SSE streams or CLI stdout log streaming).
     */
    public ProcompRuntime withObserver(ProgressObserver newObserver) {
        Objects.requireNonNull(newObserver, "observer must not be null");
        return new ProcompRuntime(
            configSource,
            stateStore,
            processRunner,
            portScanner,
            httpClient,
            projectFiles,
            gitHooksStore,
            gitRepositoryReader,
            clock,
            diagnosticStore,
            newObserver,
            coordinator
        );
    }

    public OperationCoordinator coordinator() {
        return coordinator;
    }

    public ProgressObserver observer() {
        return observer;
    }

    public DiagnosticStore diagnosticStore() {
        return diagnosticStore;
    }

    public Optional<StateStore> stateStore() {
        return stateStore;
    }

    public Optional<Clock> clock() {
        return clock;
    }

    public synchronized Result<ProjectLoader, DomainError> projectLoader() {
        if (configSource.isEmpty()) {
            return Result.err(missingPorts("ProjectLoader", List.of("ConfigSource")));
        }
        if (projectLoader.isEmpty()) {
            projectLoader = Optional.of(new ProjectLoader(configSource.get(), observer));
        }
        return Result.ok(projectLoader.get());
    }

    public synchronized Result<ProfileConfigShell, DomainError> profileConfigShell() {
        if (configSource.isEmpty()) {
            return Result.err(missingPorts("ProfileConfigShell", List.of("ConfigSource")));
        }
        if (profileConfigShell.isEmpty()) {
            profileConfigShell = Optional.of(new ProfileConfigShell(configSource.get(), observer));
        }
        return Result.ok(profileConfigShell.get());
    }

    public synchronized Result<RoutingShell, DomainError> routingShell() {
        if (stateStore.isEmpty()) {
            return Result.err(missingPorts("RoutingShell", List.of("StateStore")));
        }
        if (routingShell.isEmpty()) {
            routingShell = Optional.of(new RoutingShell(stateStore.get()));
        }
        return Result.ok(routingShell.get());
    }

    public synchronized Result<LogsShell, DomainError> logsShell() {
        List<String> missing = new ArrayList<>();
        if (stateStore.isEmpty()) {
            missing.add("StateStore");
        }
        if (clock.isEmpty()) {
            missing.add("Clock");
        }
        if (!missing.isEmpty()) {
            return Result.err(missingPorts("LogsShell", missing));
        }
        if (logsShell.isEmpty()) {
            logsShell = Optional.of(new LogsShell(stateStore.get(), clock.get(), observer));
        }
        return Result.ok(logsShell.get());
    }

    public synchronized Result<BuildShell, DomainError> buildShell() {
        List<String> missing = new ArrayList<>();
        if (stateStore.isEmpty()) {
            missing.add("StateStore");
        }
        if (processRunner.isEmpty()) {
            missing.add("ProcessRunner");
        }
        if (projectFiles.isEmpty()) {
            missing.add("ProjectFiles");
        }
        if (clock.isEmpty()) {
            missing.add("Clock");
        }
        if (!missing.isEmpty()) {
            return Result.err(missingPorts("BuildShell", missing));
        }
        if (buildShell.isEmpty()) {
            buildShell = Optional.of(new BuildShell(
                stateStore.get(),
                processRunner.get(),
                projectFiles.get(),
                clock.get(),
                observer
            ));
        }
        return Result.ok(buildShell.get());
    }

    public synchronized Result<ProcessShell, DomainError> processShell() {
        Optional<DomainError> missing = checkLifecyclePorts("ProcessShell");
        if (missing.isPresent()) {
            return Result.err(missing.get());
        }
        if (processShell.isEmpty()) {
            processShell = Optional.of(new ProcessShell(
                stateStore.get(),
                processRunner.get(),
                portScanner.get(),
                httpClient.get(),
                projectFiles.get(),
                clock.get(),
                observer
            ));
        }
        return Result.ok(processShell.get());
    }

    public synchronized Result<GatewayShell, DomainError> gatewayShell() {
        Optional<DomainError> missing = checkLifecyclePorts("GatewayShell");
        if (missing.isPresent()) {
            return Result.err(missing.get());
        }
        if (gatewayShell.isEmpty()) {
            gatewayShell = Optional.of(new GatewayShell(
                stateStore.get(),
                processRunner.get(),
                portScanner.get(),
                httpClient.get(),
                projectFiles.get(),
                clock.get(),
                observer
            ));
        }
        return Result.ok(gatewayShell.get());
    }

    public synchronized Result<GitHooksShell, DomainError> gitHooksShell() {
        if (gitHooksStore.isEmpty()) {
            return Result.err(missingPorts("GitHooksShell", List.of("GitHooksStore")));
        }
        if (gitHooksShell.isEmpty()) {
            gitHooksShell = Optional.of(new GitHooksShell(gitHooksStore.get(), observer));
        }
        return Result.ok(gitHooksShell.get());
    }

    public synchronized Result<GitShell, DomainError> gitShell() {
        List<String> missing = new ArrayList<>();
        if (stateStore.isEmpty()) {
            missing.add("StateStore");
        }
        if (processRunner.isEmpty()) {
            missing.add("ProcessRunner");
        }
        if (gitRepositoryReader.isEmpty()) {
            missing.add("GitRepositoryReader");
        }
        if (clock.isEmpty()) {
            missing.add("Clock");
        }
        if (!missing.isEmpty()) {
            return Result.err(missingPorts("GitShell", missing));
        }
        if (gitShell.isEmpty()) {
            gitShell = Optional.of(new GitShell(
                stateStore.get(),
                processRunner.get(),
                gitRepositoryReader.get(),
                clock.get(),
                observer
            ));
        }
        return Result.ok(gitShell.get());
    }

    public synchronized Result<StatusShell, DomainError> statusShell() {
        Optional<DomainError> missing = checkLifecyclePorts("StatusShell");
        if (missing.isPresent()) {
            return Result.err(missing.get());
        }
        if (statusShell.isEmpty()) {
            Optional<GitShell> maybeGit = Optional.empty();
            if (gitRepositoryReader.isPresent()) {
                Result<GitShell, DomainError> gs = gitShell();
                if (gs instanceof Result.Ok<GitShell, DomainError>(GitShell g)) {
                    maybeGit = Optional.of(g);
                }
            }
            Optional<GitHooksShell> maybeGitHooks = Optional.empty();
            if (gitHooksStore.isPresent()) {
                if (gitHooksShell.isEmpty()) {
                    gitHooksShell = Optional.of(new GitHooksShell(gitHooksStore.get(), observer));
                }
                maybeGitHooks = gitHooksShell;
            }
            if (maybeGitHooks.isPresent()) {
                statusShell = Optional.of(new StatusShell(
                    stateStore.get(),
                    processRunner.get(),
                    portScanner.get(),
                    httpClient.get(),
                    projectFiles.get(),
                    clock.get(),
                    observer,
                    maybeGit,
                    maybeGitHooks.get()
                ));
            } else {
                statusShell = Optional.of(new StatusShell(
                    stateStore.get(),
                    processRunner.get(),
                    portScanner.get(),
                    httpClient.get(),
                    projectFiles.get(),
                    clock.get(),
                    observer,
                    maybeGit
                ));
            }
        }
        return Result.ok(statusShell.get());
    }

    public synchronized Result<DiagnosticShell, DomainError> diagnosticShell() {
        if (clock.isEmpty()) {
            return Result.err(missingPorts("DiagnosticShell", List.of("Clock")));
        }
        if (diagnosticShell.isEmpty()) {
            diagnosticShell = Optional.of(new DiagnosticShell(diagnosticStore, clock.get()));
        }
        return Result.ok(diagnosticShell.get());
    }

    private Optional<DomainError> checkLifecyclePorts(String shellName) {
        List<String> missing = new ArrayList<>();
        if (stateStore.isEmpty()) {
            missing.add("StateStore");
        }
        if (processRunner.isEmpty()) {
            missing.add("ProcessRunner");
        }
        if (portScanner.isEmpty()) {
            missing.add("PortScanner");
        }
        if (httpClient.isEmpty()) {
            missing.add("HttpClient");
        }
        if (projectFiles.isEmpty()) {
            missing.add("ProjectFiles");
        }
        if (clock.isEmpty()) {
            missing.add("Clock");
        }
        return missing.isEmpty() ? Optional.empty() : Optional.of(missingPorts(shellName, missing));
    }

    private static DomainError missingPorts(String shellName, List<String> missing) {
        return DomainError.of(
            "PORT_NOT_CONFIGURED",
            shellName + " requires configured port(s): " + String.join(", ", missing)
        );
    }

    public static final class Builder {

        private Optional<ConfigSource> configSource = Optional.empty();
        private Optional<StateStore> stateStore = Optional.empty();
        private Optional<ProcessRunner> processRunner = Optional.empty();
        private Optional<PortScanner> portScanner = Optional.empty();
        private Optional<HttpClient> httpClient = Optional.empty();
        private Optional<ProjectFiles> projectFiles = Optional.empty();
        private Optional<GitHooksStore> gitHooksStore = Optional.empty();
        private Optional<GitRepositoryReader> gitRepositoryReader = Optional.empty();
        private Optional<Clock> clock = Optional.empty();
        private DiagnosticStore diagnosticStore = DiagnosticStore.noop();
        private ProgressObserver observer = ProgressObserver.noop();

        private Builder() {}

        public Builder configSource(ConfigSource configSource) {
            this.configSource = Optional.ofNullable(configSource);
            return this;
        }

        public Builder stateStore(StateStore stateStore) {
            this.stateStore = Optional.ofNullable(stateStore);
            return this;
        }

        public Builder processRunner(ProcessRunner processRunner) {
            this.processRunner = Optional.ofNullable(processRunner);
            return this;
        }

        public Builder portScanner(PortScanner portScanner) {
            this.portScanner = Optional.ofNullable(portScanner);
            return this;
        }

        public Builder httpClient(HttpClient httpClient) {
            this.httpClient = Optional.ofNullable(httpClient);
            return this;
        }

        public Builder projectFiles(ProjectFiles projectFiles) {
            this.projectFiles = Optional.ofNullable(projectFiles);
            return this;
        }

        public Builder gitHooksStore(GitHooksStore gitHooksStore) {
            this.gitHooksStore = Optional.ofNullable(gitHooksStore);
            return this;
        }

        public Builder gitRepositoryReader(GitRepositoryReader gitRepositoryReader) {
            this.gitRepositoryReader = Optional.ofNullable(gitRepositoryReader);
            return this;
        }

        public Builder clock(Clock clock) {
            this.clock = Optional.ofNullable(clock);
            return this;
        }

        public Builder diagnosticStore(DiagnosticStore diagnosticStore) {
            this.diagnosticStore = Objects.requireNonNull(diagnosticStore, "diagnosticStore must not be null");
            return this;
        }

        public Builder observer(ProgressObserver observer) {
            this.observer = Objects.requireNonNull(observer, "observer must not be null");
            return this;
        }

        public ProcompRuntime build() {
            return new ProcompRuntime(
                configSource,
                stateStore,
                processRunner,
                portScanner,
                httpClient,
                projectFiles,
                gitHooksStore,
                gitRepositoryReader,
                clock,
                diagnosticStore,
                observer,
                new OperationCoordinator()
            );
        }
    }
}
