# Coding Standards

Judgement-call standards enforced during implementation and `/code-review`. Mechanical rules (imports, FCIS purity, non-null, complexity, SpotBugs/FindSecBugs, Closure JS typing, banned Glossary synonyms, HTML/CSS/docs contracts, formatting) are enforced deterministically by Gradle in Ring 1 (`ArchUnitRulesTest`, `ContractRulesTest`, `ArchitectureRulesTest`, Error Prone/NullAway, SpotBugs, PMD, Closure Compiler, Spotless) — do not re-audit what tooling already checks.

## Overrides to Generic `/code-review` Smell Baselines

This repository uses **Domain Modeling Made Functional (DMMF)** + **FCIS** + **Java 25 ADTs** (locked by `docs/adr/0011-fcis-hexagonal-dmmf.md`). The following repo standards explicitly override generic OO smell heuristics:

- **Pure functions over immutable `record`s are NOT *Feature Envy*.** Do not suggest moving domain functions into mutable stateful objects.
- **Exhaustive `switch` expressions over `sealed interface` sum types are NOT *Repeated Switches*.** Prefer explicit pattern matching over inheritance hierarchies.
- **1 production adapter + 1 in-memory test fake = 2 real adapters.** Do not flag FCIS `shell/ports/` interfaces as *Speculative Generality*.

## Modality Isolation

- Keep `DomainError` messages in `core/` and `shell/` strictly in domain terms (`GLOSSARY.md`). Never embed CLI command names, subcommands, flag syntax (such as `--kill-conflict`, `--config`, or `'procomp gateway start'`), HTTP status codes, or DOM selectors in `core/` or `shell/` error strings; add modality usage hints in `cli/` or `web/` only.

## Reuse Shared Primitives

- Reuse existing shared helpers rather than copying local variants across modules:
  - `Result.castError()` for propagating typed errors across `Result<T, E>` return types.
  - `CliFormat` for CLI option parsing (`--timeout`, positive integer seconds), table rendering, duration formatting, and JSON null helpers.
  - `ProcessLifecycle` for shared `Service`/`Gateway` discovery, inspection, start orchestration, health waiting, and teardown.

## Domain Clarity, Humble Shell & State-Space Reduction

- **The Humble Shell Law (~100% Pure Core):** Never place domain conditionals, validation rules, state transitions, or scattered mutable fields in `shell/`, `platform/`, `cli/`, or `web/`. Keep business logic in pure `core/` functions/effect machines; `shell/` gathers inputs via ports, calls `core/`, and executes returned actions.
- **Collapse products ($\times$) into sums ($+$):** Prefer `sealed interface` + `record` sum types over flat records with booleans or `Optional` fields whenever field presence depends on state (make illegal states unrepresentable; see `docs/adr/0002-non-null-illegal-states-unrepresentable.md`). Avoid `Optional` method parameters and never use `null` in `core/`.
- **Store only essential state (*Out of the Tar Pit*):** Never store derived fields (`filteredRows`, `selectedCount`, `allSelected`, `isDirty`); compute them in pure selectors.
- **The Anti-`if` Bug-Fix Law:** When fixing a bug where *"X happened while in state Y"*, do not add another `if (!isY)` guard as the first reflex; reshape the state machine/sum type so the illegal state cannot be reached.
- **Tag sensitive data:** Wrap new secrets in `Secret<T>` and PII in `Pii<T>` in `core/`; never pass raw credential strings through domain records or call `Secret.reveal()` from `diagnostics/`.
- Prefer small domain enums or records over raw status strings whenever the set of values is closed.
- Keep `shell/ports/` narrow: avoid adding port methods without an active caller in `src/`.
- Avoid middle-man wrapper types that only forward fields from an inner record without adding domain behavior.
- **Spec-to-Verification Parity:** Every new user-facing control, endpoint, or state transition in a PR must ship with an automated behavioral test exercising it.

## Web UI State & Spinners

- Derive cell spinners from server-reported transitional domain state (`STOPPING`, `BuildRun` `RUNNING`/`QUEUED`, `GitRun` `RUNNING`/`QUEUED`, and `activeOperations`) through a single helper (`isCellBusy`) so CLI-initiated and UI-initiated operations render identically after any refresh. Never spin on passive `UNHEALTHY` health status.
- Keep client-only pending state strictly to the single reference-counted HTTP request-acknowledgement map (`inFlightCells`). Avoid adding parallel per-action `pending*` Sets or Maps that drift from refreshed server state.
- Always pass `{ force: true }` on post-action status refreshes so an earlier in-flight poll cannot swallow or overwrite the post-action state.

## Resilience & Operator Visibility

- Pull retry, backoff, timeout, and lifecycle state transitions into `core/` as pure `(State, Event) -> (NextState, List<Effect>)` state machines.
- Every I/O port call must have an explicit bounded timeout measured via `Clock`.
- Surface saturation, margins, and explainable state rather than opaque binary health failures.
