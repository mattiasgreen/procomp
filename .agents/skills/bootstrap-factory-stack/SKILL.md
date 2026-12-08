---
name: bootstrap-factory-stack
description: "Bootstrap a new repository with the canonical DMMF + FCIS + Hexagonal architecture, mechanical linter suite, Concentric Verification Rings, and curated workflow skills. Replaces Node/TS-only setup skills."
disable-model-invocation: true
---

# Bootstrap Factory Stack (Greenfield)

Scaffold a new repository from **`https://github.com/mattiasgreen/base`** so all mechanical gates pass on Day 0 before the first feature is written.

## 0. Locate `base` Source

Resolve templates and blueprints in this order:
1. Local plugin/repo checkout (sibling `../../stacks/` and `../../blueprints/` relative to this `SKILL.md`, or `c:\dev\repos\base`).
2. Remote GitHub repository `mattiasgreen/base` via `gh api repos/mattiasgreen/base/contents/<path>` or a shallow clone into a temp dir.

## 1. Confirm Stack Profile (Ask Once, Concisely)

1. Target stack (default: `jvm25-vanilla-es6` — JDK 25 + Gradle + Pure Vanilla ES6 + Closure Compiler; zero `npm`).
2. Runtime shape: zero-dep JEP 458 CLI/app, or minimal-dep JVM library/extension?
3. Includes a Web UI (`web/`)?
4. Issue tracker: GitHub Issues or local `.scratch/`?

## 2. Stamp Templates & Blueprints

From `base/stacks/<stack>/` and `base/blueprints/<stack>/`:

1. Instantiate repo root docs:
   - `AGENTS.md` (from `templates/AGENTS.md.template`, customized with project name and Ring 0–3 commands).
   - `CODING_STANDARDS.md` (from `templates/CODING_STANDARDS.md.template` — preserves DMMF overrides over `/code-review` OO smells).
   - `GLOSSARY.md` (from `templates/GLOSSARY.md.template`).
   - `docs/adr/0001-fcis-hexagonal-dmmf.md` (locks FCIS + Hexagonal so `/improve-codebase-architecture` never collapses boundaries).
2. Instantiate build & mechanical gates (`build.gradle.kts`, `gradle.properties`, `config/pmd/ruleset.xml`, `ArchitectureRulesTest.java`, `ContractRulesTest.java`) with `core/`, `shell/ports/`, `platform/`, `cli/`, and optional `web/core/` + `web/shell/`.
3. Include `Result<T, E>`, `DomainError`, `Secret<T>`, and `Pii<T>` in `core/common/`.

## 3. Compose (Do Not Fork) Workflow Skills

- Install Matt Pocock's workflow skills (`software-factory`, `domain-modeling`, `tdd`, `code-review`, `implement`, `grilling`, `to-spec`, `to-tickets`, `triage`, `diagnosing-bugs`, `retro`, `writing-for-agents`).
- **Exclude** TS/Node-only skills (`setup-ts-deep-modules`, `setup-pre-commit`, `migrate-to-shoehorn`).
- Include `base/skills/frontend-vanilla-es6` when the repo has a Web UI.

## 4. Day-0 Verification Gate

Run Ring 1 (`./gradlew fastCheck -q --console=plain`) and Ring 2 (`./gradlew check -q --console=plain`). Do not finish until every mechanical gate, ArchUnit rule, and smoke check passes cleanly with Gradle configuration cache enabled.
