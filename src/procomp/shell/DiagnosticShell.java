package procomp.shell;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.diagnostics.DiagnosticAnonymizer;
import procomp.core.diagnostics.DiagnosticEvent;
import procomp.core.project.Project;
import procomp.core.routing.Route;
import procomp.shell.ports.Clock;
import procomp.shell.ports.DiagnosticStore;
import procomp.shell.ports.DiagnosticStore.DiagnosticQuery;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Use-case orchestrator for querying a Project's Diagnostic Log and exporting anonymized diagnostic bundles.
 */
public final class DiagnosticShell {

    public static final Duration DEFAULT_EXPORT_WINDOW = Duration.ofHours(24);

    private final DiagnosticStore diagnosticStore;
    private final Clock clock;

    public DiagnosticShell(DiagnosticStore diagnosticStore, Clock clock) {
        this.diagnosticStore = Objects.requireNonNull(diagnosticStore, "diagnosticStore must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public Result<List<DiagnosticEvent>, DomainError> query(Project project, DiagnosticQuery query) {
        Objects.requireNonNull(project, "project must not be null");
        Objects.requireNonNull(query, "query must not be null");
        return diagnosticStore.readRecent(project.name(), query);
    }

    public Result<DiagnosticAnonymizer.ExportBundle, DomainError> export(
        Project project,
        ExportRequest request,
        Optional<DiagnosticAnonymizer.ProjectSnapshot> snapshot
    ) {
        Objects.requireNonNull(project, "project must not be null");
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(snapshot, "snapshot must not be null");

        Optional<Instant> effectiveSince = request.all()
            ? Optional.empty()
            : request.since().or(() -> Optional.of(clock.now().minus(DEFAULT_EXPORT_WINDOW)));
        int effectiveLimit = request.all() ? 0 : request.limit();

        DiagnosticQuery query = new DiagnosticQuery(
            effectiveSince,
            Optional.empty(),
            Optional.empty(),
            false,
            true,
            effectiveLimit,
            request.all()
        );
        Result<List<DiagnosticEvent>, DomainError> readRes = diagnosticStore.readRecent(project.name(), query);
        if (readRes instanceof Result.Err<List<DiagnosticEvent>, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        List<DiagnosticEvent> events = ((Result.Ok<List<DiagnosticEvent>, DomainError>) readRes).value();

        DiagnosticAnonymizer.ExportBundle bundle = DiagnosticAnonymizer.export(
            new DiagnosticAnonymizer.ExportInput(
                project,
                request.host(),
                events,
                request.includeSnapshot() ? snapshot : Optional.empty(),
                request.format(),
                request.anonymize()
            )
        );
        return Result.ok(bundle);
    }

    public static DiagnosticAnonymizer.ProjectSnapshot snapshotFromStatus(StatusShell.EstateStatus report) {
        Objects.requireNonNull(report, "report must not be null");
        Map<String, String> routing = new LinkedHashMap<>();
        List<DiagnosticAnonymizer.ServiceSnapshotRow> rows = new ArrayList<>(report.services().size());
        for (StatusShell.ServiceStatusRow row : report.services()) {
            routing.put(row.service(), row.route().name());
            rows.add(new DiagnosticAnonymizer.ServiceSnapshotRow(
                row.service(),
                row.route().name(),
                row.ownership().name(),
                row.lifecycle().name() + row.health().map(h -> "/" + h.name()).orElse(""),
                row.build().displayState().name(),
                row.port()
            ));
        }
        Optional<String> gwSummary = report.gateway().report().map(gw ->
            gw.discovery().ownership().name() + " / " + gw.discovery().lifecycle().name()
                + gw.discovery().health().map(h -> "/" + h.name()).orElse("")
                + " (port " + gw.gateway().port() + ", sync=" + gw.drift().syncStatus().name() + ")"
        );
        return new DiagnosticAnonymizer.ProjectSnapshot(routing, rows, gwSummary);
    }

    public static DiagnosticAnonymizer.ProjectSnapshot snapshotFromRoutes(Map<String, Route> routes) {
        Objects.requireNonNull(routes, "routes must not be null");
        Map<String, String> routing = new LinkedHashMap<>();
        for (Map.Entry<String, Route> entry : routes.entrySet()) {
            routing.put(entry.getKey(), entry.getValue().name());
        }
        return new DiagnosticAnonymizer.ProjectSnapshot(routing, List.of(), Optional.empty());
    }

    public record ExportRequest(
        DiagnosticAnonymizer.HostMetadata host,
        DiagnosticAnonymizer.ExportFormat format,
        boolean anonymize,
        boolean includeSnapshot,
        Optional<Instant> since,
        int limit,
        boolean all
    ) {
        public ExportRequest {
            Objects.requireNonNull(host, "host must not be null");
            Objects.requireNonNull(format, "format must not be null");
            Objects.requireNonNull(since, "since must not be null");
            if (limit < 0) {
                throw new IllegalArgumentException("limit must be non-negative");
            }
        }
    }
}
