package procomp.core.process;

/**
 * Pure health-check outcome observed for a {@link ProcessLifecycleState#RUNNING} Process.
 * Absent whenever a Process is {@code STOPPED}, {@code STOPPING}, or {@code CRASHED}.
 */
public enum HealthStatus {
    HEALTHY,
    UNHEALTHY
}
