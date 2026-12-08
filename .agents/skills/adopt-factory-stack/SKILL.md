---
name: adopt-factory-stack
description: "Audit an existing (brownfield) repository against `base` patterns and adopt mechanical guardrails incrementally as a ratchet using FreezingArchRule."
disable-model-invocation: true
---

# Adopt Factory Stack (Brownfield Ratchet)

Bring an existing repository onto **`https://github.com/mattiasgreen/base`** DMMF + FCIS + mechanical enforcement standards **without** boiling the ocean.

## 0. Locate `base` Source

Read `patterns/01..07`, `stacks/<stack>/`, and `blueprints/<stack>/` from:
1. Local plugin/repo checkout (sibling `../../` relative to this `SKILL.md`, or `c:\dev\repos\base`).
2. Remote GitHub repository `mattiasgreen/base` via `gh api repos/mattiasgreen/base/contents/<path>` or a shallow clone into a temp dir.

## 1. Audit Against `base/patterns/01..07`

Inspect the repo and report a concise gap table covering:
- **Architecture & Precedence:** Missing `docs/adr/0001-fcis-hexagonal-dmmf.md`, missing `CODING_STANDARDS.md` DMMF overrides, missing Ring 0–3 routing in `AGENTS.md`.
- **Mechanical Gates:** Missing Error Prone/NullAway, SpotBugs/FindSecBugs, PMD, Closure Compiler (`lintWebJs`), ArchUnit, HTML/CSS/DOM/Docs contract tests, or `..core..` PITest.
- **Security & Resilience:** Raw credential/PII fields not wrapped in `Secret<T>`/`Pii<T>`, missing timeouts, duplicate ADR numbers, or imperative retry/timeout loops trapped in `shell/`.

## 2. Adopt as a Ratchet (Zero Big-Bang Rewrites)

1. Add `docs/adr/0001` (or next sequential ADR) + `CODING_STANDARDS.md` overrides first.
2. Add `ArchitectureRulesTest.java` wrapping any rule with pre-existing violations in **`FreezingArchRule.freeze(rule)`**:
   - Existing violations are frozen in a committed baseline store.
   - **All new and modified code is 100% compliant from Day 1.**
3. Wire Gradle configuration cache + build cache + Ring 0–3 tasks (`lintWebJs`, `lint`, `fastCheck`, `check`).
4. Verify Ring 1 (`./gradlew fastCheck -q --console=plain`) passes green before committing.

## 3. Burn Down Debt Incrementally

File small, independent tickets for burning down frozen violations and migrating imperative `shell/` loops into pure `core/` effect machines. Never weaken a gate to make a PR pass.
