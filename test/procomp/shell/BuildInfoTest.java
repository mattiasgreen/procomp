package procomp.shell;

import procomp.Assert;

import java.util.Optional;

public final class BuildInfoTest {

    public static void testParseValidBuildInfoProperties() {
        String props = """
            commit=8c3ffc7
            buildTime=2026-12-01T10:25:00Z
            """;
        BuildInfo info = BuildInfo.parse(props);
        Assert.assertEquals("8c3ffc7", info.commit(), "commit hash parsed");
        Assert.assertEquals(Optional.of("2026-12-01T10:25:00Z"), info.buildTime(), "buildTime parsed");
    }

    public static void testParseDirtyCommitAndTrimsWhitespace() {
        String props = """
            commit = 8c3ffc7-dirty
            buildTime =  2026-12-01T10:25:00Z
            """;
        BuildInfo info = BuildInfo.parse(props);
        Assert.assertEquals("8c3ffc7-dirty", info.commit(), "dirty commit preserved");
        Assert.assertEquals(Optional.of("2026-12-01T10:25:00Z"), info.buildTime(), "trimmed buildTime");
    }

    public static void testParseBlankOrMissingFieldsFallBackToDev() {
        BuildInfo empty = BuildInfo.parse("");
        Assert.assertEquals(BuildInfo.DEV_COMMIT, empty.commit(), "empty falls back to dev");
        Assert.assertEquals(Optional.empty(), empty.buildTime(), "empty buildTime");

        BuildInfo onlyCommit = BuildInfo.parse("commit=abc1234\nbuildTime=   \n");
        Assert.assertEquals("abc1234", onlyCommit.commit(), "commit parsed");
        Assert.assertEquals(Optional.empty(), onlyCommit.buildTime(), "blank buildTime becomes empty");
    }

    public static void testCurrentReturnsDevFallbackInTestClasspath() {
        Assert.assertEquals(BuildInfo.DEV, BuildInfo.current(), "test classpath without generated JAR falls back to DEV");
    }
}
