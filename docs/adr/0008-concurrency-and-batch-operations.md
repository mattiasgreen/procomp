---
status: accepted
---

# Bounded-Parallel Batch Operations, Explicit Target Scopes, and Per-Target Coordination

`procomp` executes multi-target `Service` and `Repository` batch operations (`start`, `restart`, `stop`, `build`, and `git`) with workload-tuned bounded virtual-thread parallelism, continue-on-error outcome reporting, explicit read-only `--profile <name>` / `--all` target scoping, and per-target in-flight coordination in `procomp.shell` (replacing `ApiRouter`'s coarse global mutation lock).

## Considered Options

- **Unbounded parallelism across all operations:** Fast for I/O-bound `Discovery` and `stop`, but spawning 10+ Spring Boot JVMs or running 10+ Maven/Gradle builds simultaneously thrashes laptop CPU/RAM, trips health-check timeouts, and causes build lock collisions when multiple `Service`s share a `workingDir`.
- **Sequential fail-fast execution (previous `build`/`stop`/`start` health-wait behavior):** Simple, but painfully slow on multi-service slices (10 × 4s graceful stops = 40s; 10 × 30s builds = 5m) and hides the status of remaining `Service`s when one fails mid-batch.
- **Drop persisted `Routing Table` (`routing.json`) and switch to stateless noun-first CLI (`procomp profile <name> <verb>`):** Eliminates ambient state, but breaks declarative `Gateway` drift detection (`procomp status` / `procomp gateway status`) and ad-hoc single-`Service` `LOCAL`/`REMOTE` toggling without mutating Git-tracked `procomp.json`.
- **Global `ApiRouter` `mutationLock` across long-running actions (previous Web UI behavior):** Simple mutex, but violates ADR 0004 by blocking unrelated `Service` starts/stops, `Routing Table` edits, and `Gateway` reconciliation for up to 30s during a single `start` health wait.
- **Workload-tuned bounded parallelism + continue-on-error + persisted `Routing Table` with `--profile` selector + per-target `shell/` guards (chosen):** Preserves UNIX separation and declarative `Gateway` drift detection while making scope explicit, avoiding JVM/build resource storms, and keeping the Web UI control plane responsive.

## Consequences

- **Workload-tuned concurrency defaults (overridable via `-j`/`--jobs`):**
  - `build`: default `2`, automatically serialized within any shared `workingDir` to prevent monorepo build-tool lock collisions.
  - `start` / `restart`: default `3` concurrent booting `Service`s (bounded startup waves via `Semaphore` around `spawn → waitUntilHealthy`, giving each `Service` its own health timeout; already-`HEALTHY` targets consume no slot).
  - `git`: default `6` (deduplicated per unique `Repository`).
  - `stop`: default `8` (parallel graceful shutdown after a single batch port snapshot).
- **Continue-on-error with fail-fast pre-flight `Conflict` guard:** Batch `build`, `start` health-wait, `restart`, `stop`, and `git` process all targets and return deterministic `Project`-ordered per-target outcomes (non-zero exit if any failed). `start` Phase 1 pre-flight `Conflict` detection remains strictly fail-fast before spawning any `Process`.
- **Read-only `--profile <name>` targeting & scoped Discovery:** Batch commands accept `--profile <name>` to target a `Profile`'s `LOCAL` `Service`s/`Repository`s without mutating `routing.json`. `StatusShell` and `GET /api/status?scope=local` support `LOCAL`-scoped `Discovery` so large estates refresh quickly when focused on the active slice.
- **Per-target coordination in `procomp.shell`:** Short-lived locks protect `Routing Table` and `Gateway` mutations, while per-`Service` and per-`Repository` in-flight guards prevent conflicting concurrent operations on the same target without blocking unrelated work.
- **Web UI responsiveness & safety:** Batch `Build` and `Git` run asynchronously (`202 Accepted`) with immediate inline per-cell spinners; `start`/`restart` stream over SSE; auto-refresh is user-controlled (checkbox + interval selector + manual Refresh button spinner); and every Web UI bulk action targeting more than one `Service`/`Repository` requires explicit `<dialog>` confirmation showing target count, target list, and verbatim CLI command.
