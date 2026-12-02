package procomp.platform;

import procomp.Assert;
import procomp.core.process.HostMemory;
import procomp.core.process.ProcessMemory;

import java.util.Map;
import java.util.Optional;

public final class OsRssParserTest {

    public static void testParsesWindowsTasklistCsvAcrossLocales() {
        String output = String.join("\r\n",
            "\"java.exe\",\"4201\",\"Console\",\"1\",\"245,120 K\"",
            "\"java.exe\",\"4202\",\"Console\",\"1\",\"180\u00A0500 K\"",
            "\"node.exe\",\"4203\",\"Console\",\"1\",\"64.000 K\"",
            "\"wiremock,test.exe\",\"4204\",\"Console\",\"1\",\"92 100 K\"",
            "INFO: No tasks are running which match the specified criteria.",
            ""
        );

        Map<Long, Long> parsed = OsRssParser.parseWindowsTasklistCsv(output);
        Assert.assertEquals(4, parsed.size(), "parsed 4 valid rows");
        Assert.assertEquals(245_120L * 1024L, parsed.get(4201L), "US comma KiB -> bytes");
        Assert.assertEquals(180_500L * 1024L, parsed.get(4202L), "Swedish/French NBSP KiB -> bytes");
        Assert.assertEquals(64_000L * 1024L, parsed.get(4203L), "German dot KiB -> bytes");
        Assert.assertEquals(92_100L * 1024L, parsed.get(4204L), "Image name with comma + space separator");
    }

    public static void testParsesPosixPsRssOutput() {
        String output = String.join("\n",
            "  4201  245120",
            "4202\t180500",
            "   invalid line",
            "  -5  100",
            "  4203  0",
            ""
        );

        Map<Long, Long> parsed = OsRssParser.parsePosixPsRss(output);
        Assert.assertEquals(3, parsed.size(), "parsed 3 valid POSIX rows");
        Assert.assertEquals(245_120L * 1024L, parsed.get(4201L), "PID 4201");
        Assert.assertEquals(180_500L * 1024L, parsed.get(4202L), "PID 4202");
        Assert.assertEquals(0L, parsed.get(4203L), "PID 4203 with 0 KiB");
    }

    public static void testParsesWindowsPowerShellMemoryOutput() {
        String output = String.join("\r\n",
            "4201,251002880,368050176",
            "4202,184832000,221564928",
            "bad-line",
            "-1,100,200",
            ""
        );

        Map<Long, ProcessMemory> parsed = OsRssParser.parseWindowsPowerShellMemory(output);
        Assert.assertEquals(2, parsed.size(), "parsed 2 valid PowerShell memory rows");
        Assert.assertEquals(ProcessMemory.of(251_002_880L, 368_050_176L), parsed.get(4201L), "PID 4201 RSS+Private");
        Assert.assertEquals(ProcessMemory.of(184_832_000L, 221_564_928L), parsed.get(4202L), "PID 4202 RSS+Private");
    }

    public static void testParsesLinuxProcStatusAndMeminfo() {
        String status = String.join("\n",
            "Name:\tjava",
            "VmRSS:\t  204800 kB",
            "RssAnon:\t  180000 kB",
            "VmData:\t  300000 kB",
            ""
        );
        ProcessMemory mem = OsRssParser.parseLinuxProcStatus(status);
        Assert.assertEquals(Optional.of(204_800L * 1024L), mem.rssBytes(), "Linux VmRSS");
        Assert.assertEquals(Optional.of(180_000L * 1024L), mem.privateBytes(), "Linux RssAnon");

        String meminfo = String.join("\n",
            "MemTotal:       16384000 kB",
            "MemFree:         2000000 kB",
            "MemAvailable:    6144000 kB",
            "CommitLimit:    24576000 kB",
            "Committed_AS:   14336000 kB",
            ""
        );
        HostMemory host = OsRssParser.parseLinuxMeminfo(meminfo).orElseThrow();
        Assert.assertEquals(16_384_000L * 1024L, host.totalPhysicalBytes(), "MemTotal");
        Assert.assertEquals(Optional.of(6_144_000L * 1024L), host.availablePhysicalBytes(), "MemAvailable");
        Assert.assertEquals(Optional.of(24_576_000L * 1024L), host.commitLimitBytes(), "CommitLimit");
        Assert.assertEquals(Optional.of(14_336_000L * 1024L), host.systemCommittedBytes(), "Committed_AS");
        Assert.assertEquals(Optional.of(10_240_000L * 1024L), host.commitAvailableBytes(), "commitAvailableBytes");
    }
}
