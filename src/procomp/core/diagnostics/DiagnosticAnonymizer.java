package procomp.core.diagnostics;

import procomp.core.project.Project;
import procomp.core.project.RepositoryRef;
import procomp.core.project.ServiceDefinition;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure, deterministic, structure-aware anonymizer and bundle renderer for Diagnostic Logs.
 * Zero I/O, zero system clock/property access, zero {@code java.net} usage.
 */
public final class DiagnosticAnonymizer {

    private static final Set<String> SAFE_TOOLS = Set.of(
        "java", "java.exe", "mvn", "mvn.cmd", "mvnw", "mvnw.cmd",
        "gradle", "gradle.bat", "gradlew", "gradlew.bat",
        "npm", "npm.cmd", "npx", "npx.cmd", "node", "node.exe",
        "python", "python3", "python.exe", "dotnet", "go", "cargo",
        "netstat", "netstat.exe", "lsof", "ss", "git", "git.exe",
        "pwsh", "powershell", "powershell.exe", "bash", "sh", "cmd", "cmd.exe"
    );

    private static final Set<String> SAFE_ENV_KEYS = Set.of(
        "PORT", "JAVA_HOME", "SPRING_PROFILES_ACTIVE", "NODE_ENV", "PATH",
        "MAVEN_OPTS", "GRADLE_OPTS", "SERVER_PORT", "TZ"
    );

    private static final Pattern URL_PATTERN = Pattern.compile("(https?://)([^/\\s:]+)(:\\d+)?(/[^\\s\"']*)?");
    private static final Pattern ARTIFACT_PATTERN = Pattern.compile("(?i)((?:[a-z0-9_-]+\\.)+(?:jar|war|ear|zip|tar\\.gz|tgz))");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("[a-zA-Z0-9._%+-]+@(?:[a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}");
    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern JWT_PATTERN = Pattern.compile("eyJ[A-Za-z0-9_-]{6,}\\.eyJ[A-Za-z0-9_-]{6,}\\.[A-Za-z0-9_-]{6,}");
    private static final Pattern IPV4_PATTERN = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");
    private static final Pattern WIN_ABS_PATH_PATTERN = Pattern.compile("[A-Za-z]:\\\\[^\\s\"'<>|]+");
    private static final Pattern POSIX_HOME_PATH_PATTERN = Pattern.compile("/(?:Users|home)/[^/\\s\"']+(/[^\\s\"']*)?");

    private DiagnosticAnonymizer() {}

    public enum ExportFormat {
        MARKDOWN("md"),
        JSONL("jsonl");

        private final String label;

        ExportFormat(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public static Optional<ExportFormat> fromCli(String raw) {
            Objects.requireNonNull(raw, "raw must not be null");
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "md", "markdown" -> Optional.of(MARKDOWN);
                case "jsonl", "ndjson" -> Optional.of(JSONL);
                default -> Optional.empty();
            };
        }
    }

    public record HostMetadata(
        String osFamily,
        String osArch,
        String javaVersion,
        String userHome,
        String stateDir,
        String username
    ) {
        public HostMetadata {
            Objects.requireNonNull(osFamily, "osFamily");
            Objects.requireNonNull(osArch, "osArch");
            Objects.requireNonNull(javaVersion, "javaVersion");
            Objects.requireNonNull(userHome, "userHome");
            Objects.requireNonNull(stateDir, "stateDir");
            Objects.requireNonNull(username, "username");
        }
    }

    public record ServiceSnapshotRow(
        String serviceName,
        String route,
        String owner,
        String health,
        String buildDisplay,
        Optional<Integer> port
    ) {
        public ServiceSnapshotRow {
            Objects.requireNonNull(serviceName, "serviceName");
            Objects.requireNonNull(route, "route");
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(health, "health");
            Objects.requireNonNull(buildDisplay, "buildDisplay");
            Objects.requireNonNull(port, "port");
        }
    }

    public record ProjectSnapshot(
        Map<String, String> routingTable,
        List<ServiceSnapshotRow> statuses,
        Optional<String> gatewaySummary
    ) {
        public ProjectSnapshot {
            routingTable = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(routingTable)));
            statuses = List.copyOf(Objects.requireNonNull(statuses));
            Objects.requireNonNull(gatewaySummary);
        }
    }

    public record ExportInput(
        Project project,
        HostMetadata host,
        List<DiagnosticEvent> events,
        Optional<ProjectSnapshot> snapshot,
        ExportFormat format,
        boolean anonymize
    ) {
        public ExportInput {
            Objects.requireNonNull(project, "project");
            Objects.requireNonNull(host, "host");
            events = List.copyOf(Objects.requireNonNull(events, "events"));
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(format, "format");
        }
    }

    public record RedactionSummary(
        int services,
        int repositories,
        int hosts,
        int envKeys,
        int envValues,
        int paths,
        int tokens
    ) {
        public String formatLine() {
            return "Pseudonymized " + services + " services, " + repositories + " repositories, " + hosts + " hosts, "
                + envKeys + " env keys, " + envValues + " env values, " + paths + " paths, " + tokens + " tokens";
        }
    }

    public record ExportBundle(
        String content,
        RedactionSummary summary,
        Map<String, String> reverseMap
    ) {
        public ExportBundle {
            Objects.requireNonNull(content, "content");
            Objects.requireNonNull(summary, "summary");
            reverseMap = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(reverseMap)));
        }
    }

    public static ExportBundle export(ExportInput input) {
        Objects.requireNonNull(input, "input must not be null");
        if (!input.anonymize()) {
            String rawContent = renderBundle(
                input.project().name(),
                input.host(),
                input.snapshot(),
                input.events(),
                input.format(),
                false
            );
            return new ExportBundle(rawContent, new RedactionSummary(0, 0, 0, 0, 0, 0, 0), Map.of());
        }

        State state = new State(input.project(), input.host());
        List<DiagnosticEvent> scrubbedEvents = new ArrayList<>(input.events().size());
        for (DiagnosticEvent event : input.events()) {
            scrubbedEvents.add(state.scrubEvent(event));
        }

        Optional<ProjectSnapshot> scrubbedSnapshot = input.snapshot().map(state::scrubSnapshot);
        String projectLabel = State.PROJECT_ALIAS;
        HostMetadata safeHost = new HostMetadata(
            input.host().osFamily(),
            input.host().osArch(),
            input.host().javaVersion(),
            "<HOME>",
            "<STATE_DIR>",
            "<USER>"
        );
        String content = renderBundle(projectLabel, safeHost, scrubbedSnapshot, scrubbedEvents, input.format(), true);
        return new ExportBundle(content, state.summary(), state.reverseMap());
    }

    private static String renderBundle(
        String projectName,
        HostMetadata host,
        Optional<ProjectSnapshot> snapshot,
        List<DiagnosticEvent> events,
        ExportFormat format,
        boolean anonymized
    ) {
        if (format == ExportFormat.JSONL) {
            StringBuilder sb = new StringBuilder();
            for (DiagnosticEvent event : events) {
                sb.append(DiagnosticCodec.toJsonLine(event)).append('\n');
            }
            return sb.toString();
        }

        StringBuilder md = new StringBuilder();
        md.append("# procomp Diagnostic Export").append(anonymized ? " (Anonymized)" : " (Raw)").append("\n\n");
        md.append("## Environment\n\n");
        md.append("- **Project:** `").append(projectName).append("`\n");
        md.append("- **OS:** `").append(host.osFamily()).append("` (`").append(host.osArch()).append("`)\n");
        md.append("- **Java:** `").append(host.javaVersion()).append("`\n");
        md.append("- **Events:** ").append(events.size()).append("\n\n");

        if (snapshot.isPresent()) {
            ProjectSnapshot snap = snapshot.get();
            md.append("## Project Snapshot\n\n");
            snap.gatewaySummary().ifPresent(gw -> md.append("- **Gateway:** ").append(gw).append("\n\n"));
            if (!snap.statuses().isEmpty()) {
                md.append("| Service | Route | Owner | Health | Build | Port |\n");
                md.append("| :--- | :--- | :--- | :--- | :--- | :--- |\n");
                for (ServiceSnapshotRow row : snap.statuses()) {
                    md.append("| `").append(row.serviceName()).append("` | ")
                        .append(row.route()).append(" | ")
                        .append(row.owner()).append(" | ")
                        .append(row.health()).append(" | ")
                        .append(row.buildDisplay()).append(" | ")
                        .append(row.port().map(Object::toString).orElse("—")).append(" |\n");
                }
                md.append("\n");
            } else if (!snap.routingTable().isEmpty()) {
                md.append("| Service | Route |\n| :--- | :--- |\n");
                for (Map.Entry<String, String> entry : snap.routingTable().entrySet()) {
                    md.append("| `").append(entry.getKey()).append("` | ").append(entry.getValue()).append(" |\n");
                }
                md.append("\n");
            }
        }

        md.append("## Diagnostic Log (UTC JSONL)\n\n```jsonl\n");
        for (DiagnosticEvent event : events) {
            md.append(DiagnosticCodec.toJsonLine(event)).append('\n');
        }
        md.append("```\n");
        return md.toString();
    }

    private static final class State {
        static final String PROJECT_ALIAS = "project-01";
        final Map<String, String> serviceAliases = new LinkedHashMap<>();
        final Map<String, String> profileAliases = new LinkedHashMap<>();
        final Map<String, String> builderAliases = new LinkedHashMap<>();
        final Map<String, String> runtimeAliases = new LinkedHashMap<>();
        final Map<String, String> repositoryAliases = new LinkedHashMap<>();
        final Map<String, String> hostAliases = new LinkedHashMap<>();
        final Map<String, String> envKeyAliases = new LinkedHashMap<>();
        final Map<String, String> artifactAliases = new LinkedHashMap<>();
        final Map<String, String> exactDictionary = new LinkedHashMap<>();
        final Map<String, String> reverseMap = new TreeMap<>();

        int envValueRedactions = 0;
        int pathRedactions = 0;
        int tokenRedactions = 0;

        State(Project project, HostMetadata host) {
            register(project.name(), PROJECT_ALIAS);

            List<String> sortedServices = new ArrayList<>(project.services().keySet());
            Collections.sort(sortedServices);
            for (int i = 0; i < sortedServices.size(); i++) {
                String svcName = sortedServices.get(i);
                String alias = String.format(Locale.ROOT, "service-%02d", i + 1);
                serviceAliases.put(svcName, alias);
                register(svcName, alias);
                ServiceDefinition def = project.services().get(svcName);
                if (def != null) {
                    String proxyAlias = String.format(Locale.ROOT, "/svc-%02d", i + 1);
                    register(def.proxyPath(), proxyAlias);
                    def.remoteUrl().ifPresent(this::registerUrlHost);
                }
            }

            List<String> sortedProfiles = new ArrayList<>(project.profiles().keySet());
            Collections.sort(sortedProfiles);
            for (int i = 0; i < sortedProfiles.size(); i++) {
                String name = sortedProfiles.get(i);
                String alias = String.format(Locale.ROOT, "profile-%02d", i + 1);
                profileAliases.put(name, alias);
                register(name, alias);
            }

            List<String> sortedBuilders = new ArrayList<>(project.builders().keySet());
            Collections.sort(sortedBuilders);
            for (int i = 0; i < sortedBuilders.size(); i++) {
                String name = sortedBuilders.get(i);
                String alias = String.format(Locale.ROOT, "builder-%02d", i + 1);
                builderAliases.put(name, alias);
                register(name, alias);
            }

            List<String> sortedRuntimes = new ArrayList<>(project.runtimes().keySet());
            Collections.sort(sortedRuntimes);
            for (int i = 0; i < sortedRuntimes.size(); i++) {
                String name = sortedRuntimes.get(i);
                String alias = String.format(Locale.ROOT, "runtime-%02d", i + 1);
                runtimeAliases.put(name, alias);
                register(name, alias);
            }

            List<RepositoryRef> sortedRepos = new ArrayList<>(project.repositories());
            sortedRepos.sort(Comparator.comparing(r -> r.root().toString()));
            for (int i = 0; i < sortedRepos.size(); i++) {
                RepositoryRef repo = sortedRepos.get(i);
                String alias = String.format(Locale.ROOT, "repo-%02d", i + 1);
                repositoryAliases.put(repo.root().toString(), alias);
                registerPathVariants(repo.root().toString(), "<REPOS_ROOT>/" + alias);
                Path fileName = repo.root().getFileName();
                if (fileName != null && !fileName.toString().isBlank()) {
                    register(fileName.toString(), alias);
                }
                repo.remoteUrl().ifPresent(this::registerUrlHost);
            }

            project.gateway().ifPresent(gw -> {
                gw.fallbackRemote().ifPresent(fb -> registerUrlHost(fb.targetUrl()));
                gw.workingDir().ifPresent(wd -> registerPathVariants(wd.toString(), "<GATEWAY_DIR>"));
            });

            if (!host.stateDir().isBlank()) {
                registerPathVariants(host.stateDir(), "<STATE_DIR>");
            }
            project.repositoriesRoot().ifPresent(rr -> registerPathVariants(rr.toString(), "<REPOS_ROOT>"));
            registerPathVariants(project.configPath().toString(), "<CONFIG_DIR>/procomp.json");
            registerPathVariants(project.configDir().toString(), "<CONFIG_DIR>");
            if (!host.userHome().isBlank()) {
                registerPathVariants(host.userHome(), "<HOME>");
            }
            if (!host.username().isBlank()) {
                register(host.username(), "<USER>");
            }
        }

        private void register(String real, String alias) {
            if (real.isBlank() || real.equals(alias)) {
                return;
            }
            exactDictionary.putIfAbsent(real, alias);
            reverseMap.putIfAbsent(alias, real);
        }

        private void registerPathVariants(String rawPath, String alias) {
            if (rawPath.isBlank()) {
                return;
            }
            register(rawPath, alias);
            String forward = rawPath.replace('\\', '/');
            if (!forward.equals(rawPath)) {
                register(forward, alias);
            }
            String backward = rawPath.replace('/', '\\');
            if (!backward.equals(rawPath)) {
                register(backward, alias);
            }
        }

        private String registerUrlHost(String url) {
            Matcher m = URL_PATTERN.matcher(url);
            if (!m.find()) {
                return url;
            }
            String host = m.group(2);
            if (isLoopbackHost(host)) {
                return host;
            }
            return hostAliases.computeIfAbsent(host, h -> {
                String alias = String.format(Locale.ROOT, "host-%02d.example.invalid", hostAliases.size() + 1);
                register(h, alias);
                return alias;
            });
        }

        DiagnosticEvent scrubEvent(DiagnosticEvent event) {
            Optional<String> scrubbedTarget = event.target().map(this::scrubTarget);
            return switch (event) {
                case DiagnosticEvent.SessionStarted s -> new DiagnosticEvent.SessionStarted(
                    s.ts(),
                    s.runId(),
                    s.category(),
                    scrubbedTarget,
                    s.modality(),
                    scrubText(s.invocation()),
                    s.osName(),
                    s.osArch(),
                    s.javaVersion()
                );
                case DiagnosticEvent.SessionFinished s -> new DiagnosticEvent.SessionFinished(
                    s.ts(),
                    s.runId(),
                    s.category(),
                    scrubbedTarget,
                    s.modality(),
                    scrubText(s.invocation()),
                    s.statusCode(),
                    s.durationMs(),
                    s.error().map(this::scrubText)
                );
                case DiagnosticEvent.CommandExecuted c -> new DiagnosticEvent.CommandExecuted(
                    c.ts(),
                    c.runId(),
                    c.category(),
                    scrubbedTarget,
                    c.kind(),
                    c.workingDir().map(this::scrubPath),
                    scrubArgv(c.argv()),
                    scrubEnv(c.envDisplay()),
                    c.stdoutLog().map(this::scrubPath),
                    c.stderrLog().map(this::scrubPath),
                    c.pid(),
                    c.exitCode(),
                    c.durationMs(),
                    c.error().map(this::scrubText)
                );
                case DiagnosticEvent.HttpExchange h -> new DiagnosticEvent.HttpExchange(
                    h.ts(),
                    h.runId(),
                    h.category(),
                    scrubbedTarget,
                    h.method(),
                    scrubUrl(h.url()),
                    h.statusCode(),
                    h.durationMs(),
                    h.error().map(this::scrubText)
                );
                case DiagnosticEvent.DiagnosticMessage m -> {
                    Map<String, String> scrubbedDetails = new LinkedHashMap<>();
                    for (Map.Entry<String, String> entry : m.details().entrySet()) {
                        scrubbedDetails.put(entry.getKey(), scrubText(entry.getValue()));
                    }
                    yield new DiagnosticEvent.DiagnosticMessage(
                        m.ts(),
                        m.runId(),
                        m.category(),
                        scrubbedTarget,
                        scrubText(m.message()),
                        scrubbedDetails
                    );
                }
            };
        }

        ProjectSnapshot scrubSnapshot(ProjectSnapshot snap) {
            Map<String, String> routes = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : snap.routingTable().entrySet()) {
                routes.put(scrubTarget(entry.getKey()), entry.getValue());
            }
            List<ServiceSnapshotRow> rows = new ArrayList<>(snap.statuses().size());
            for (ServiceSnapshotRow row : snap.statuses()) {
                rows.add(new ServiceSnapshotRow(
                    scrubTarget(row.serviceName()),
                    row.route(),
                    row.owner(),
                    row.health(),
                    row.buildDisplay(),
                    row.port()
                ));
            }
            return new ProjectSnapshot(routes, rows, snap.gatewaySummary().map(this::scrubText));
        }

        private String scrubTarget(String raw) {
            String svc = serviceAliases.get(raw);
            if (svc != null) {
                return svc;
            }
            String prof = profileAliases.get(raw);
            if (prof != null) {
                return prof;
            }
            if ("gateway".equalsIgnoreCase(raw)) {
                return "gateway";
            }
            return scrubText(raw);
        }

        private List<String> scrubArgv(List<String> argv) {
            if (argv.isEmpty()) {
                return List.of();
            }
            List<String> out = new ArrayList<>(argv.size());
            for (int i = 0; i < argv.size(); i++) {
                String arg = argv.get(i);
                if (i == 0) {
                    out.add(scrubExecutable(arg));
                } else {
                    out.add(scrubArg(arg));
                }
            }
            return out;
        }

        private String scrubExecutable(String exe) {
            String base = basename(exe).toLowerCase(Locale.ROOT);
            if (SAFE_TOOLS.contains(base)) {
                return base;
            }
            return scrubPath(exe);
        }

        private String scrubArg(String arg) {
            if (arg.startsWith("-Xmx") || arg.startsWith("-Xms") || arg.startsWith("-XX:")) {
                return arg;
            }
            if (arg.startsWith("-D") && arg.contains("=")) {
                int eq = arg.indexOf('=');
                String key = arg.substring(2, eq);
                tokenRedactions++;
                if (key.equals("server.port") || key.equals("spring.profiles.active")) {
                    return "-D" + key + "=<redacted>";
                }
                return "-D<prop>=<redacted>";
            }
            if (arg.startsWith("--") && arg.contains("=")) {
                int eq = arg.indexOf('=');
                String flag = arg.substring(0, eq);
                if (flag.equals("--port") || flag.equals("--shell") || flag.equals("--format")) {
                    return arg;
                }
                tokenRedactions++;
                return flag + "=<redacted>";
            }
            return scrubText(scrubArtifacts(arg));
        }

        private Map<String, String> scrubEnv(Map<String, String> env) {
            Map<String, String> out = new LinkedHashMap<>();
            for (String key : env.keySet()) {
                String safeKey = SAFE_ENV_KEYS.contains(key)
                    ? key
                    : envKeyAliases.computeIfAbsent(key, k -> {
                        String alias = String.format(Locale.ROOT, "ENV_%02d", envKeyAliases.size() + 1);
                        reverseMap.putIfAbsent(alias, k);
                        return alias;
                    });
                envValueRedactions++;
                out.put(safeKey, "<redacted>");
            }
            return out;
        }

        private String scrubPath(String raw) {
            String result = scrubText(scrubArtifacts(raw));
            if (!result.equals(raw)) {
                pathRedactions++;
            }
            return result;
        }

        private String scrubUrl(String raw) {
            Matcher m = URL_PATTERN.matcher(raw);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String scheme = m.group(1);
                String host = m.group(2);
                String port = m.group(3) == null ? "" : m.group(3);
                String path = m.group(4) == null ? "" : scrubText(m.group(4));
                String safeHost = isLoopbackHost(host) ? host : registerUrlHost(m.group(0));
                m.appendReplacement(sb, Matcher.quoteReplacement(scheme + safeHost + port + path));
            }
            m.appendTail(sb);
            return scrubText(sb.toString());
        }

        private String scrubArtifacts(String text) {
            Matcher m = ARTIFACT_PATTERN.matcher(text);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String file = m.group(1);
                String lower = file.toLowerCase(Locale.ROOT);
                String ext = lower.endsWith(".tar.gz")
                    ? file.substring(file.length() - ".tar.gz".length())
                    : file.substring(file.lastIndexOf('.'));
                String alias = artifactAliases.computeIfAbsent(file, f -> {
                    String a = String.format(Locale.ROOT, "artifact-%02d%s", artifactAliases.size() + 1, ext);
                    reverseMap.putIfAbsent(a, f);
                    return a;
                });
                m.appendReplacement(sb, Matcher.quoteReplacement(alias));
            }
            m.appendTail(sb);
            return sb.toString();
        }

        private String scrubText(String text) {
            if (text.isEmpty()) {
                return "";
            }
            String result = scrubArtifacts(text);

            // Replace URLs (preserving loopback + port, pseudonymizing remote hosts)
            Matcher urlM = URL_PATTERN.matcher(result);
            StringBuilder urlSb = new StringBuilder();
            while (urlM.find()) {
                String scheme = urlM.group(1);
                String host = urlM.group(2);
                String port = urlM.group(3) == null ? "" : urlM.group(3);
                String path = urlM.group(4) == null ? "" : urlM.group(4);
                String safeHost = isLoopbackHost(host) ? host : registerUrlHost(urlM.group(0));
                urlM.appendReplacement(urlSb, Matcher.quoteReplacement(scheme + safeHost + port + path));
            }
            urlM.appendTail(urlSb);
            result = urlSb.toString();

            // Longest-match-first dictionary replacement
            List<Map.Entry<String, String>> entries = new ArrayList<>(exactDictionary.entrySet());
            entries.sort((a, b) -> Integer.compare(b.getKey().length(), a.getKey().length()));
            for (Map.Entry<String, String> entry : entries) {
                String key = entry.getKey();
                if (key.length() < 2) {
                    continue;
                }
                boolean isPathLike = key.contains("/") || key.contains("\\") || key.contains(":");
                if (isPathLike) {
                    result = replaceIgnoreCase(result, key, entry.getValue());
                } else {
                    result = result.replace(key, entry.getValue());
                }
            }

            // Residual sensitive patterns
            result = replacePattern(result, BEARER_PATTERN, "$1<redacted-token>");
            result = replacePattern(result, JWT_PATTERN, "<redacted-jwt>");
            result = replacePattern(result, EMAIL_PATTERN, "<redacted-email>");
            result = scrubNonLoopbackIps(result);
            result = replacePathPattern(result, WIN_ABS_PATH_PATTERN, "<PATH>");
            result = replacePathPattern(result, POSIX_HOME_PATH_PATTERN, "<HOME>/<PATH>");
            return result;
        }

        private String replacePattern(String input, Pattern pattern, String replacement) {
            Matcher m = pattern.matcher(input);
            if (!m.find()) {
                return input;
            }
            tokenRedactions++;
            return pattern.matcher(input).replaceAll(replacement);
        }

        private String replacePathPattern(String input, Pattern pattern, String replacement) {
            Matcher m = pattern.matcher(input);
            if (!m.find()) {
                return input;
            }
            pathRedactions++;
            return pattern.matcher(input).replaceAll(Matcher.quoteReplacement(replacement));
        }

        private String scrubNonLoopbackIps(String input) {
            Matcher m = IPV4_PATTERN.matcher(input);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String ip = m.group();
                if (ip.equals("127.0.0.1") || ip.equals("0.0.0.0")) {
                    m.appendReplacement(sb, ip);
                } else {
                    tokenRedactions++;
                    m.appendReplacement(sb, "<IP>");
                }
            }
            m.appendTail(sb);
            return sb.toString();
        }

        RedactionSummary summary() {
            return new RedactionSummary(
                serviceAliases.size(),
                repositoryAliases.size(),
                hostAliases.size(),
                envKeyAliases.size(),
                envValueRedactions,
                pathRedactions,
                tokenRedactions
            );
        }

        Map<String, String> reverseMap() {
            return reverseMap;
        }
    }

    private static boolean isLoopbackHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.equals("localhost") || lower.equals("127.0.0.1") || lower.equals("[::1]");
    }

    private static String basename(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static String replaceIgnoreCase(String text, String target, String replacement) {
        String lowerText = text.toLowerCase(Locale.ROOT);
        String lowerTarget = target.toLowerCase(Locale.ROOT);
        int idx = lowerText.indexOf(lowerTarget);
        if (idx < 0) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length());
        int pos = 0;
        while (idx >= 0) {
            sb.append(text, pos, idx).append(replacement);
            pos = idx + target.length();
            idx = lowerText.indexOf(lowerTarget, pos);
        }
        sb.append(text, pos, text.length());
        return sb.toString();
    }
}
