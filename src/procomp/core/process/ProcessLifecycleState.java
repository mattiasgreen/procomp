package procomp.core.process;

/**
 * Pure OS process lifecycle state observed for a Service or Gateway Process.
 * Orthogonal to {@link HealthStatus}, which exists only when {@link #RUNNING}.
 */
public enum ProcessLifecycleState {
    STOPPED,
    RUNNING,
    STOPPING,
    CRASHED;

    public boolean isLive() {
        return this == RUNNING || this == STOPPING;
    }
}
