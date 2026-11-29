package procomp.platform;

import procomp.Assert;
import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.diagnostics.DiagnosticCategory;
import procomp.core.diagnostics.DiagnosticEvent;
import procomp.shell.ports.DiagnosticStore.DiagnosticQuery;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class FsDiagnosticStoreTest {

    public static void testAppendRotateAcrossFiveFilesAndReadChronologically() throws Exception {
        Path tempRoot = Files.createTempDirectory("procomp-diag-store-test");
        FsStateStore stateStore = new FsStateStore("Linux", Map.of("PROCOMP_STATE_DIR", tempRoot.toString()), tempRoot);
        FsDiagnosticStore store = new FsDiagnosticStore(stateStore, 400L, 5);

        Instant base = Instant.parse("2026-11-29T01:00:00Z");
        for (int i = 0; i < 20; i++) {
            DiagnosticEvent.DiagnosticMessage msg = new DiagnosticEvent.DiagnosticMessage(
                base.plusSeconds(i),
                "run-" + i,
                DiagnosticCategory.PROCESS,
                Optional.of("orders"),
                "Event number " + i + " with padding payload to trigger file rotation cleanly",
                Map.of("idx", Integer.toString(i))
            );
            Assert.assertTrue(store.append("demo", msg).isOk(), "append " + i + " should succeed");
        }

        Path projDir = stateStore.projectStateDir("demo");
        Assert.assertTrue(Files.isRegularFile(projDir.resolve("diagnostics.jsonl")), "active diagnostics.jsonl exists");
        Assert.assertTrue(Files.isRegularFile(projDir.resolve("diagnostics.1.jsonl")), "rotated diagnostics.1.jsonl exists");
        Assert.assertFalse(Files.exists(projDir.resolve("diagnostics.5.jsonl")), "must not exceed 5 files total");

        Result<List<DiagnosticEvent>, DomainError> allRes = store.readRecent(
            "demo",
            new DiagnosticQuery(Optional.empty(), Optional.empty(), Optional.empty(), false, true, 0, true)
        );
        Assert.assertTrue(allRes.isOk(), "readRecent should succeed");
        List<DiagnosticEvent> events = ((Result.Ok<List<DiagnosticEvent>, DomainError>) allRes).value();
        Assert.assertTrue(events.size() >= 5, "should retain multiple rotated files of events, got " + events.size());
        for (int i = 1; i < events.size(); i++) {
            Assert.assertTrue(
                !events.get(i).ts().isBefore(events.get(i - 1).ts()),
                "events across rotated files must be strictly chronological"
            );
        }
        DiagnosticEvent.DiagnosticMessage last = (DiagnosticEvent.DiagnosticMessage) events.get(events.size() - 1);
        Assert.assertEquals("19", last.details().get("idx"), "newest event must be preserved");
    }

    public static void testConcurrentVirtualThreadAppendsDoNotCorrupt() throws Exception {
        Path tempRoot = Files.createTempDirectory("procomp-diag-conc-test");
        FsStateStore stateStore = new FsStateStore("Linux", Map.of("PROCOMP_STATE_DIR", tempRoot.toString()), tempRoot);
        FsDiagnosticStore store = new FsDiagnosticStore(stateStore, 1024L * 1024L, 5);

        Instant base = Instant.parse("2026-11-29T02:00:00Z");
        int workers = 8;
        int perWorker = 10;
        try (ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                int workerId = w;
                futures.add(exec.submit(() -> {
                    for (int i = 0; i < perWorker; i++) {
                        store.append("conc", new DiagnosticEvent.DiagnosticMessage(
                            base.plusMillis(workerId * 100L + i),
                            "run-" + workerId,
                            DiagnosticCategory.BUILD,
                            Optional.of("svc-" + workerId),
                            "concurrent message " + i,
                            Map.of()
                        ));
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        }

        Result<List<DiagnosticEvent>, DomainError> res = store.readRecent(
            "conc",
            new DiagnosticQuery(Optional.empty(), Optional.empty(), Optional.empty(), false, true, 0, true)
        );
        Assert.assertTrue(res.isOk(), "readRecent after concurrent appends should succeed");
        List<DiagnosticEvent> events = ((Result.Ok<List<DiagnosticEvent>, DomainError>) res).value();
        Assert.assertEquals(workers * perWorker, events.size(), "all concurrent events persisted without corruption");
    }
}
