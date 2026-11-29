package procomp.fakes;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.common.Unit;
import procomp.core.diagnostics.DiagnosticEvent;
import procomp.shell.ports.DiagnosticStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Deterministic, thread-safe in-memory {@link DiagnosticStore} fake for Level 2 tests.
 */
public final class InMemoryDiagnosticStore implements DiagnosticStore {

    private final Map<String, List<DiagnosticEvent>> byProject = new ConcurrentHashMap<>();

    @Override
    public Result<Unit, DomainError> append(String projectName, DiagnosticEvent event) {
        Objects.requireNonNull(projectName, "projectName");
        Objects.requireNonNull(event, "event");
        List<DiagnosticEvent> list = byProject.computeIfAbsent(projectName, _ -> new ArrayList<>());
        synchronized (list) {
            list.add(event);
        }
        return Result.ok(Unit.VALUE);
    }

    @Override
    public Result<List<DiagnosticEvent>, DomainError> readRecent(String projectName, DiagnosticQuery query) {
        Objects.requireNonNull(projectName, "projectName");
        Objects.requireNonNull(query, "query");
        List<DiagnosticEvent> list = byProject.get(projectName);
        if (list == null) {
            return Result.ok(List.of());
        }
        List<DiagnosticEvent> snapshot;
        synchronized (list) {
            snapshot = List.copyOf(list);
        }
        List<DiagnosticEvent> matched = new ArrayList<>();
        for (DiagnosticEvent event : snapshot) {
            if (query.matches(event)) {
                matched.add(event);
            }
        }
        if (!query.all() && query.limit() > 0 && matched.size() > query.limit()) {
            matched = matched.subList(matched.size() - query.limit(), matched.size());
        }
        return Result.ok(List.copyOf(matched));
    }

    public List<DiagnosticEvent> allEvents(String projectName) {
        List<DiagnosticEvent> list = byProject.get(projectName);
        if (list == null) {
            return List.of();
        }
        synchronized (list) {
            return List.copyOf(list);
        }
    }
}
