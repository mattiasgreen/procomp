package procomp.shell;

import procomp.core.diagnostics.DiagnosticEvent;
import procomp.shell.ports.Clock;
import procomp.shell.ports.DiagnosticStore;
import procomp.shell.ports.ProgressObserver;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Thread-safe {@link ProgressObserver} that captures all structured {@link DiagnosticEvent}s
 * for a CLI invocation or Web API request, buffers pre-project-load events, and persists them
 * unconditionally to {@link DiagnosticStore} once a Project is bound.
 */
public final class DiagnosticSession implements ProgressObserver {

    private final String runId;
    private final DiagnosticStore store;
    private final Clock clock;
    private final ProgressObserver delegate;
    private final Object lock = new Object();
    private final List<DiagnosticEvent> pendingBeforeProject = new ArrayList<>();
    private Optional<String> boundProject = Optional.empty();

    public DiagnosticSession(
        String runId,
        DiagnosticStore store,
        Clock clock,
        ProgressObserver delegate
    ) {
        this.runId = Objects.requireNonNull(runId, "runId must not be null");
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
    }

    public static String newRunId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    @Override
    public String runId() {
        return runId;
    }

    @Override
    public boolean diagnosticsEnabled() {
        return true;
    }

    public void bindProject(String projectName) {
        Objects.requireNonNull(projectName, "projectName must not be null");
        List<DiagnosticEvent> toFlush;
        synchronized (lock) {
            if (boundProject.isPresent()) {
                return;
            }
            boundProject = Optional.of(projectName);
            toFlush = List.copyOf(pendingBeforeProject);
            pendingBeforeProject.clear();
        }
        for (DiagnosticEvent event : toFlush) {
            store.append(projectName, event);
        }
    }

    @Override
    public void onEvent(ProgressEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        switch (event) {
            case ProgressEvent.StructuredDiagnostic(DiagnosticEvent diagEvent) -> {
                DiagnosticEvent normalized = diagEvent.withRunId(runId);
                record(normalized);
                if (delegate.diagnosticsEnabled()) {
                    delegate.onEvent(new ProgressEvent.StructuredDiagnostic(normalized));
                }
            }
            case ProgressEvent.Diagnostic(DiagnosticCategory cat, String message) -> {
                DiagnosticEvent.DiagnosticMessage msg = new DiagnosticEvent.DiagnosticMessage(
                    clock.now(),
                    runId,
                    cat.toCore(),
                    Optional.empty(),
                    message,
                    Map.of()
                );
                record(msg);
                if (delegate.diagnosticsEnabled()) {
                    delegate.onEvent(new ProgressEvent.StructuredDiagnostic(msg));
                }
            }
            case ProgressEvent.StatusMessage _, ProgressEvent.LogLine _ -> delegate.onEvent(event);
        }
    }

    private void record(DiagnosticEvent event) {
        Optional<String> project;
        synchronized (lock) {
            project = boundProject;
            if (project.isEmpty()) {
                if (pendingBeforeProject.size() < 64) {
                    pendingBeforeProject.add(event);
                }
                return;
            }
        }
        store.append(project.get(), event);
    }

    public Instant now() {
        return clock.now();
    }
}
