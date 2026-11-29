package procomp.shell;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Per-Project and per-target in-flight operation coordinator owned by {@link ProcompRuntime}.
 *
 * <p>Replaces coarse global locking with:</p>
 * <ul>
 *   <li>Short-lived per-Project locks for {@code Routing Table} and {@code Gateway} mutations.</li>
 *   <li>Per-{@code Service} guards for process lifecycle ({@code start}/{@code stop}/{@code restart})
 *       and {@code Build Run}s ({@code build}/{@code cancel}).</li>
 *   <li>Per-{@code Repository} guards for {@code Git Run}s ({@code clone}/{@code fetch}/{@code pull}/{@code switch}/{@code stash}/{@code cancel}).</li>
 * </ul>
 */
public final class OperationCoordinator {

    private final ConcurrentHashMap<String, ReentrantLock> routingLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ReentrantLock> gatewayLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> activeServiceProcessOps = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> activeServiceBuildOps = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> activeRepoGitOps = new ConcurrentHashMap<>();

    public ReentrantLock routingLock(String projectName) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        return routingLocks.computeIfAbsent(projectName, _ -> new ReentrantLock());
    }

    public ReentrantLock gatewayLock(String projectName) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        return gatewayLocks.computeIfAbsent(projectName, _ -> new ReentrantLock());
    }

    /**
     * Attempts to claim an exclusive process lifecycle slot for {@code (projectName, serviceName)}.
     * Returns empty if claimed, or the active operation label if another operation is already in flight.
     */
    public Optional<String> tryAcquireServiceProcess(String projectName, String serviceName, String operation) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        Objects.requireNonNull(serviceName, "serviceName must not be null");
        Objects.requireNonNull(operation, "operation must not be null");
        return Optional.ofNullable(activeServiceProcessOps.putIfAbsent(key(projectName, serviceName), operation));
    }

    public void releaseServiceProcess(String projectName, String serviceName) {
        activeServiceProcessOps.remove(key(projectName, serviceName));
    }

    /**
     * Attempts to claim an exclusive Build Run launch slot for {@code (projectName, serviceName)}.
     * Returns empty if claimed, or the active operation label if another build is already launching/running.
     */
    public Optional<String> tryAcquireServiceBuild(String projectName, String serviceName, String operation) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        Objects.requireNonNull(serviceName, "serviceName must not be null");
        Objects.requireNonNull(operation, "operation must not be null");
        return Optional.ofNullable(activeServiceBuildOps.putIfAbsent(key(projectName, serviceName), operation));
    }

    public void forceAcquireServiceBuild(String projectName, String serviceName, String operation) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        Objects.requireNonNull(serviceName, "serviceName must not be null");
        Objects.requireNonNull(operation, "operation must not be null");
        activeServiceBuildOps.put(key(projectName, serviceName), operation);
    }

    public void releaseServiceBuild(String projectName, String serviceName) {
        activeServiceBuildOps.remove(key(projectName, serviceName));
    }

    /**
     * Attempts to claim an exclusive Git Run slot for {@code (projectName, repositoryName)}.
     * Returns empty if claimed, or the active operation label if another Git operation is already in flight.
     */
    public Optional<String> tryAcquireRepositoryGit(String projectName, String repositoryName, String operation) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        Objects.requireNonNull(repositoryName, "repositoryName must not be null");
        Objects.requireNonNull(operation, "operation must not be null");
        return Optional.ofNullable(activeRepoGitOps.putIfAbsent(key(projectName, repositoryName), operation));
    }

    public void forceAcquireRepositoryGit(String projectName, String repositoryName, String operation) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        Objects.requireNonNull(repositoryName, "repositoryName must not be null");
        Objects.requireNonNull(operation, "operation must not be null");
        activeRepoGitOps.put(key(projectName, repositoryName), operation);
    }

    public void releaseRepositoryGit(String projectName, String repositoryName) {
        activeRepoGitOps.remove(key(projectName, repositoryName));
    }

    private static String key(String projectName, String target) {
        return projectName + "\0" + target;
    }
}
