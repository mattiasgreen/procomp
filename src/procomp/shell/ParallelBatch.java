package procomp.shell;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.function.Function;

/**
 * Package-private bounded-parallel execution helper built on Java 25 virtual threads and {@link Semaphore}.
 * Preserves deterministic input order in returned results and optionally serializes items sharing a group key.
 */
final class ParallelBatch {

    private ParallelBatch() {}

    /**
     * Runs {@code task} over {@code items} with at most {@code maxConcurrency} concurrent virtual threads,
     * returning results in exact input order.
     */
    static <T, R> List<R> run(List<T> items, int maxConcurrency, Function<T, R> task) {
        Objects.requireNonNull(items, "items must not be null");
        Objects.requireNonNull(task, "task must not be null");
        if (maxConcurrency < 1) {
            throw new IllegalArgumentException("maxConcurrency must be >= 1: " + maxConcurrency);
        }
        if (items.isEmpty()) {
            return List.of();
        }
        if (items.size() == 1 || maxConcurrency == 1) {
            List<R> out = new ArrayList<>(items.size());
            for (T item : items) {
                out.add(task.apply(item));
            }
            return List.copyOf(out);
        }

        Semaphore permits = new Semaphore(maxConcurrency);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<R>> futures = new ArrayList<>(items.size());
            for (T item : items) {
                futures.add(executor.submit(() -> {
                    permits.acquire();
                    try {
                        return task.apply(item);
                    } finally {
                        permits.release();
                    }
                }));
            }
            List<R> results = new ArrayList<>(items.size());
            for (Future<R> future : futures) {
                results.add(future.get());
            }
            return List.copyOf(results);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BatchInterruptedException("Interrupted during parallel batch execution", e);
        } catch (ExecutionException e) {
            throw propagateCause(e);
        }
    }

    /**
     * Runs {@code task} over {@code items} with at most {@code maxConcurrency} concurrent executions overall,
     * while guaranteeing that items mapping to the same group key execute strictly sequentially in input order.
     * Results are returned in exact original input order.
     */
    static <T, K, R> List<R> runGrouped(
        List<T> items,
        int maxConcurrency,
        Function<T, K> groupKeyFn,
        Function<T, R> task
    ) {
        Objects.requireNonNull(items, "items must not be null");
        Objects.requireNonNull(groupKeyFn, "groupKeyFn must not be null");
        Objects.requireNonNull(task, "task must not be null");
        if (maxConcurrency < 1) {
            throw new IllegalArgumentException("maxConcurrency must be >= 1: " + maxConcurrency);
        }
        if (items.isEmpty()) {
            return List.of();
        }
        if (items.size() == 1 || maxConcurrency == 1) {
            List<R> out = new ArrayList<>(items.size());
            for (T item : items) {
                out.add(task.apply(item));
            }
            return List.copyOf(out);
        }

        record IndexedItem<T>(int index, T item) {}
        record IndexedResult<R>(int index, R result) {}

        Map<K, List<IndexedItem<T>>> groups = new LinkedHashMap<>();
        for (int i = 0; i < items.size(); i++) {
            T item = items.get(i);
            K key = Objects.requireNonNull(groupKeyFn.apply(item), "group key must not be null");
            groups.computeIfAbsent(key, _ -> new ArrayList<>()).add(new IndexedItem<>(i, item));
        }

        if (groups.size() == 1) {
            List<R> out = new ArrayList<>(items.size());
            for (T item : items) {
                out.add(task.apply(item));
            }
            return List.copyOf(out);
        }

        Semaphore permits = new Semaphore(maxConcurrency);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<List<IndexedResult<R>>>> futures = new ArrayList<>(groups.size());
            for (List<IndexedItem<T>> group : groups.values()) {
                futures.add(executor.submit(() -> {
                    List<IndexedResult<R>> groupResults = new ArrayList<>(group.size());
                    for (IndexedItem<T> entry : group) {
                        permits.acquire();
                        try {
                            groupResults.add(new IndexedResult<>(entry.index(), task.apply(entry.item())));
                        } finally {
                            permits.release();
                        }
                    }
                    return groupResults;
                }));
            }
            @SuppressWarnings("unchecked")
            R[] ordered = (R[]) new Object[items.size()];
            for (Future<List<IndexedResult<R>>> future : futures) {
                for (IndexedResult<R> entry : future.get()) {
                    ordered[entry.index()] = entry.result();
                }
            }
            List<R> out = new ArrayList<>(items.size());
            for (R r : ordered) {
                out.add(Objects.requireNonNull(r));
            }
            return List.copyOf(out);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BatchInterruptedException("Interrupted during grouped parallel batch execution", e);
        } catch (ExecutionException e) {
            throw propagateCause(e);
        }
    }

    private static RuntimeException propagateCause(ExecutionException e) {
        Throwable cause = e.getCause();
        if (cause instanceof RuntimeException re) {
            return re;
        }
        if (cause instanceof Error err) {
            throw err;
        }
        return new IllegalStateException("Unexpected checked exception in parallel batch execution", cause);
    }

    /**
     * Unchecked marker thrown when a parallel batch is interrupted so callers can map it to a typed {@code DomainError}.
     */
    static final class BatchInterruptedException extends RuntimeException {
        BatchInterruptedException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
