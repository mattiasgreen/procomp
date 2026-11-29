package procomp.platform;

import procomp.core.diagnostics.DiagnosticAnonymizer;
import procomp.core.diagnostics.ShellDialect;

import java.nio.file.Path;
import java.time.ZoneId;

/**
 * Host OS/JVM metadata helper isolated in {@code platform/}.
 */
public final class HostEnvironment {

    private HostEnvironment() {}

    public static String osName() {
        return System.getProperty("os.name", "unknown");
    }

    public static String osArch() {
        return System.getProperty("os.arch", "unknown");
    }

    public static String javaVersion() {
        return System.getProperty("java.version", "unknown");
    }

    public static ZoneId localZone() {
        return ZoneId.systemDefault();
    }

    public static ShellDialect defaultShellDialect() {
        return ShellDialect.forOsName(osName());
    }

    public static DiagnosticAnonymizer.HostMetadata hostMetadata(Path projectStateDir) {
        return new DiagnosticAnonymizer.HostMetadata(
            osName(),
            osArch(),
            javaVersion(),
            System.getProperty("user.home", ""),
            projectStateDir.toString(),
            System.getProperty("user.name", "")
        );
    }
}
