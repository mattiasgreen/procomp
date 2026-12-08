package procomp.cli;

import procomp.core.common.Json;
import procomp.core.common.Result;
import procomp.core.gateway.GatewayDriftReport;
import procomp.core.process.Ownership;
import procomp.core.project.Project;
import procomp.shell.DomainJson;
import procomp.shell.GatewayShell.GatewayStatusReport;
import procomp.shell.StatusShell.EstateStatus;
import procomp.shell.StatusShell.GatewaySummary;
import procomp.shell.StatusShell.ServiceStatusRow;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * CLI argument parser and table/JSON renderer for {@code procomp status [--json]}.
 */
public final class StatusCli {

    private static final String USAGE = "Usage: procomp status [--json]";

    public sealed interface Action permits Action.Show {
        record Show(boolean json) implements Action {}
    }

    private StatusCli() {}

    public static Result<Action, String> parse(List<String> args) {
        boolean json = false;
        for (String arg : args) {
            if ("--json".equals(arg)) {
                json = true;
            } else if (arg.startsWith("-")) {
                return Result.err("Unknown option '" + arg + "' for 'status'. " + USAGE);
            } else {
                return Result.err("Unexpected argument '" + arg + "' for 'status'. " + USAGE);
            }
        }
        return Result.ok(new Action.Show(json));
    }

    static int execute(Action action, Project project, CliRuntime runtime) {
        return runtime.handleResult(
            runtime.statusShell().flatMap(shell -> shell.status(project)),
            status -> {
                if (action instanceof Action.Show(boolean json) && json) {
                    renderJson(status, runtime.out());
                } else {
                    renderText(status, runtime.out());
                }
            }
        );
    }

    private static void renderText(EstateStatus status, PrintWriter out) {
        out.println("Project: " + status.project());
        if (status.services().isEmpty()) {
            out.println("No services configured in project '" + status.project() + "'.");
        } else {
            List<List<String>> rows = new ArrayList<>(status.services().size());
            for (ServiceStatusRow row : status.services()) {
                rows.add(List.of(
                    row.service(),
                    row.route().name(),
                    formatOwner(row.ownership(), row.provenance()),
                    row.lifecycle().name(),
                    row.health().map(Enum::name).orElse("-"),
                    row.build().displayState().name(),
                    row.git().map(g -> g.compactDisplay()).orElse("NO_REPO"),
                    row.port().map(Object::toString).orElse("-"),
                    row.pid().map(Object::toString).orElse("-"),
                    row.uptime().map(CliFormat::formatDuration).orElse("-"),
                    row.rssBytes().map(CliFormat::formatBytes).orElse("-"),
                    row.privateBytes().map(CliFormat::formatBytes).orElse("-"),
                    row.stale() ? "YES" : "no"
                ));
            }
            CliFormat.renderTable(
                out,
                List.of("SERVICE", "ROUTE", "OWNER", "STATE", "HEALTH", "BUILD", "GIT", "PORT", "PID", "UPTIME", "RSS", "PRIVATE", "STALE"),
                rows
            );
        }
        out.println(formatGatewayLine(status.gateway()));
        formatMemorySummaryLine(status).ifPresent(out::println);
        if (status.gitHooks().isPresent() && status.gitHooks().get().hasWarnings()) {
            out.println(GitHooksCli.formatWarningLine(status.gitHooks().get()));
        }
    }

    private static Optional<String> formatMemorySummaryLine(EstateStatus status) {
        if (status.totalRssBytes().isEmpty() && status.totalPrivateBytes().isEmpty() && status.hostMemory().isEmpty()) {
            return Optional.empty();
        }
        List<String> parts = new ArrayList<>();
        status.totalRssBytes().ifPresent(b -> parts.add(CliFormat.formatBytes(b) + " RSS"));
        status.totalPrivateBytes().ifPresent(b -> parts.add(CliFormat.formatBytes(b) + " Private"));

        int serviceCount = 0;
        for (ServiceStatusRow row : status.services()) {
            if (row.rssBytes().isPresent() || row.privateBytes().isPresent()) {
                serviceCount++;
            }
        }
        boolean hasGateway = status.gateway().report().isPresent()
            && (status.gateway().report().get().rssBytes().isPresent()
                || status.gateway().report().get().privateBytes().isPresent());
        boolean hasProcomp = status.procompMemory().isPresent();
        List<String> sources = new ArrayList<>();
        if (serviceCount > 0) {
            sources.add(serviceCount + (serviceCount == 1 ? " service" : " services"));
        }
        if (hasGateway) {
            sources.add("Gateway");
        }
        if (hasProcomp) {
            sources.add("procomp");
        }
        StringBuilder sb = new StringBuilder();
        if (!parts.isEmpty()) {
            sb.append("Memory: ").append(String.join(" / ", parts));
            if (!sources.isEmpty()) {
                sb.append(" (").append(String.join(" + ", sources)).append(")");
            }
        }
        if (status.hostMemory().isPresent()) {
            var host = status.hostMemory().get();
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            sb.append("Host RAM: ").append(CliFormat.formatBytes(host.totalPhysicalBytes()));
            host.availablePhysicalBytes().ifPresent(avail ->
                sb.append(" (").append(CliFormat.formatBytes(avail)).append(" free)")
            );
            if (host.systemCommittedBytes().isPresent() && host.commitLimitBytes().isPresent()) {
                sb.append(" | Commit: ")
                    .append(CliFormat.formatBytes(host.systemCommittedBytes().get()))
                    .append(" / ")
                    .append(CliFormat.formatBytes(host.commitLimitBytes().get()));
                host.commitAvailableBytes().ifPresent(left ->
                    sb.append(" (").append(CliFormat.formatBytes(left)).append(" left)")
                );
            }
        }
        return Optional.of(sb.toString());
    }

    private static void renderJson(EstateStatus status, PrintWriter out) {
        out.println(Json.stringify(DomainJson.estateStatus(status)));
    }

    private static String formatGatewayLine(GatewaySummary summary) {
        if (summary.report().isEmpty()) {
            return "Gateway: not configured";
        }
        GatewayStatusReport report = summary.report().get();
        String owner = formatOwner(report.discovery().ownership(), report.discovery().provenance());
        String state = report.discovery().lifecycle().name()
            + report.discovery().health().map(h -> " (" + h.name() + ")").orElse("");
        String pidPart = report.discovery().pid().map(p -> ", PID " + p).orElse("");
        String rssPart = report.rssBytes().map(b -> ", " + CliFormat.formatBytes(b) + " RSS").orElse("");
        String privPart = report.privateBytes().map(b -> ", " + CliFormat.formatBytes(b) + " Private").orElse("");
        GatewayDriftReport drift = report.drift();
        String syncLabel = switch (drift.syncStatus()) {
            case IN_SYNC -> "IN SYNC";
            case OFFLINE -> "OFFLINE";
            case DRIFTED -> "DRIFTED (" + (drift.drifted().size() + drift.staleMappings().size()) + ")";
        };
        return "Gateway: port " + report.gateway().port() + ", " + owner + ", " + state + pidPart + rssPart + privPart + ", " + syncLabel;
    }

    private static String formatOwner(Ownership ownership, Optional<String> provenance) {
        if (ownership == Ownership.UNMANAGED && provenance.isPresent()) {
            return ownership.name() + " (" + provenance.get() + ")";
        }
        return ownership.name();
    }
}
