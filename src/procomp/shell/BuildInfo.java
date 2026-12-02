package procomp.shell;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;

/**
 * Immutable build metadata (git commit hash and UTC ISO-8601 build timestamp) embedded into
 * {@code procomp.jar} during {@code gradlew assemble}, with a safe {@code "dev"} fallback
 * when launched directly from source (JEP 458).
 */
public record BuildInfo(String commit, Optional<String> buildTime) {

    public static final String DEV_COMMIT = "dev";
    public static final String RESOURCE_PATH = "META-INF/procomp-build-info.properties";
    public static final BuildInfo DEV = new BuildInfo(DEV_COMMIT, Optional.empty());

    private static final BuildInfo CURRENT = loadFromClasspath();

    public BuildInfo {
        Objects.requireNonNull(commit, "commit must not be null");
        Objects.requireNonNull(buildTime, "buildTime must not be null");
        String trimmedCommit = commit.trim();
        commit = trimmedCommit.isEmpty() ? DEV_COMMIT : trimmedCommit;
        buildTime = buildTime.map(String::trim).filter(s -> !s.isEmpty());
    }

    public static BuildInfo current() {
        return CURRENT;
    }

    public static BuildInfo parse(String propertiesText) {
        Objects.requireNonNull(propertiesText, "propertiesText must not be null");
        Properties props = new Properties();
        try {
            props.load(new StringReader(propertiesText));
        } catch (IOException ignored) {
            return DEV;
        }
        String rawCommit = props.getProperty("commit", "");
        String rawBuildTime = props.getProperty("buildTime");
        return new BuildInfo(
            Objects.requireNonNullElse(rawCommit, ""),
            Optional.ofNullable(rawBuildTime)
        );
    }

    private static BuildInfo loadFromClasspath() {
        ClassLoader cl = BuildInfo.class.getClassLoader();
        if (cl == null) {
            return DEV;
        }
        try (InputStream in = cl.getResourceAsStream(RESOURCE_PATH)) {
            if (in == null) {
                return DEV;
            }
            return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            return DEV;
        }
    }
}
