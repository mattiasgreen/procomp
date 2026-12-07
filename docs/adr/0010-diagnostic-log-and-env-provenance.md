---
status: accepted
---

# Always-On Diagnostic Log, Env Provenance Masking, and Anonymized Export

`procomp` previously emitted verbose diagnostics only as transient relative-time lines (`[+0.124s]`) to CLI `stderr` when `-v` was passed, redacted all environment variable values uniformly in `SecretEnv`, and had no way to inspect historical OS commands or safely share diagnostic logs with external tools (such as AI assistants) without leaking proprietary identifiers.

We adopt three coupled boundaries:

1. **Always-on, single-level `Diagnostic Log` per `Project`:** Every `procomp` CLI and Web UI operation unconditionally appends structured, UTC ISO-8601 JSONL events (including all `workload` and `probe` `Command Record`s, HTTP exchanges, sessions, and diagnostic notes) to `<state-dir>/<project>/diagnostics.jsonl`, rotating at 10 MB × 5 files (50 MB cap) with thread-safe and cross-process locking and best-effort non-fatal writes.
2. **Env provenance masking (refining the blanket redaction rule):** Rather than redacting every environment variable value indiscriminately, `procomp` tracks the winning provenance of each overlaid key: literal/template values from `procomp.json` are shown in `Command Record`s so developers can copy-paste reproducible shell commands, while values from `.env` files (`<masked:.env>`) and any value tainted by `${env:VAR}` host-environment references (`<masked:host-env:VAR>`) are always masked. Inherited host OS environment variables are never logged.
3. **Anonymized-by-default export excluding raw `Process` logs:** `procomp diag export` anonymizes by default (explicit `--raw` required to opt out) using deterministic, structure-aware pseudonymization driven by the resolved `Project` model, masking all env values (including `procomp.json` values) and strictly excluding raw Service, Gateway, and Build Run `stdout`/`stderr` logs so proprietary application data cannot leak.

## Considered Options

- **Opt-in persistence (only when `-v` is passed):** Avoids background disk writes, but forces users to reproduce unexpected bugs with `-v` before any diagnostic history exists.
- **Two log levels (`INFO` persisted vs. `TRACE` opt-in) or Web UI poll suppression:** Reduces disk churn when a visible Web UI tab polls every 2.5s, but adds conditional logging rules and risks missing probe evidence; instead we keep persistence simple and unconditional with a 50 MB rotation cap (and rely on the Web UI's existing hidden-tab poll pause).
- **Blanket env redaction (status quo):** Maximally conservative, but makes logged OS commands useless for diagnosing configuration issues or reproducing Service/Build launches locally.
- **Regex-only log scrubbing for AI export:** Misses arbitrary company, service, repository, and hostname strings; structure-aware deterministic pseudonymization using the `Project` dictionary preserves cross-event correlation (`service-01`) while stripping proprietary identifiers.

## Consequences

- `procomp.json` literal `env` values are treated as non-secret configuration and appear in local `Diagnostic Log`s and `-v` output; secrets must live in `.env` files or `${env:VAR}` host references.
- In anonymized exports, *all* env values (including `procomp.json` literals) are masked as defense-in-depth.
- All pure diagnostic formatting, shell translation, and anonymization logic lives in `core/` (accepting `Instant`, `ZoneId`, and `ShellDialect` explicitly) so `core/` remains 100% pure and ready for bytecode-level ArchUnit checks.
- Note on ADR numbering: re-check against `master` if rebasing past parallel feature branches that also add ADRs.
