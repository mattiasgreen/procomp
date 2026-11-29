package procomp.shell;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Level 2 tests for {@link ParallelBatch} and {@link OperationCoordinator}.
 */
public final class ParallelBatchAndCoordinatorTest {

    public static void testBoundedParallelPreservesInputOrderAndRespectsLimit() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxSeen = new AtomicInteger();
        List<Integer> items = List.of(1, 2, 3, 4, 5, 6, 7, 8);

        List<String> results = ParallelBatch.run(items, 3, n -> {
            int cur = active.incrementAndGet();
            maxSeen.accumulateAndGet(cur, Math::max);
            try {
                Thread.sleep(15);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                active.decrementAndGet();
            }
            return "item-" + n;
        });

        assertEquals(List.of("item-1", "item-2", "item-3", "item-4", "item-5", "item-6", "item-7", "item-8"), results,
            "ParallelBatch.run must preserve input order");
        if (maxSeen.get() > 3) {
            throw new AssertionError("Expected max concurrency <= 3, saw " + maxSeen.get());
        }
    }

    public static void testGroupedParallelSerializesSharedKeyAndParallelizesDistinctKeys() {
        record Work(String group, String id) {}
        List<Work> items = List.of(
            new Work("dir-a", "a1"),
            new Work("dir-b", "b1"),
            new Work("dir-a", "a2"),
            new Work("dir-c", "c1"),
            new Work("dir-b", "b2")
        );

        ConcurrentHashMap<String, AtomicInteger> activePerGroup = new ConcurrentHashMap<>();
        AtomicInteger totalActive = new AtomicInteger();
        AtomicInteger maxTotal = new AtomicInteger();

        List<String> results = ParallelBatch.runGrouped(items, 2, Work::group, w -> {
            AtomicInteger grp = activePerGroup.computeIfAbsent(w.group(), _ -> new AtomicInteger());
            if (grp.incrementAndGet() > 1) {
                throw new AssertionError("Concurrent execution inside shared group " + w.group());
            }
            int cur = totalActive.incrementAndGet();
            maxTotal.accumulateAndGet(cur, Math::max);
            try {
                Thread.sleep(15);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                totalActive.decrementAndGet();
                grp.decrementAndGet();
            }
            return w.id();
        });

        assertEquals(List.of("a1", "b1", "a2", "c1", "b2"), results, "runGrouped must preserve original input order");
        if (maxTotal.get() > 2) {
            throw new AssertionError("Expected max total concurrency <= 2, saw " + maxTotal.get());
        }
    }

    public static void testCoordinatorGuardsPerTargetWithoutBlockingUnrelatedTargets() {
        OperationCoordinator coord = new OperationCoordinator();
        if (coord.tryAcquireServiceProcess("proj", "svc-a", "start").isPresent()) {
            throw new AssertionError("First acquire for svc-a should succeed");
        }
        if (coord.tryAcquireServiceProcess("proj", "svc-a", "stop").isEmpty()) {
            throw new AssertionError("Conflicting acquire for svc-a should be rejected");
        }
        if (coord.tryAcquireServiceProcess("proj", "svc-b", "start").isPresent()) {
            throw new AssertionError("Unrelated svc-b should not be blocked by svc-a");
        }
        coord.releaseServiceProcess("proj", "svc-a");
        if (coord.tryAcquireServiceProcess("proj", "svc-a", "stop").isPresent()) {
            throw new AssertionError("Re-acquire after release should succeed");
        }
        coord.releaseServiceProcess("proj", "svc-a");
        coord.releaseServiceProcess("proj", "svc-b");
    }

    private static void assertEquals(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message + " | expected=" + expected + ", actual=" + actual);
        }
    }
}
