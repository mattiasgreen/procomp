---
name: frontend-vanilla-es6
description: "First-pass-green guide for Zero-NPM Pure Vanilla ES6 frontends: MVU, RemoteData, URL-addressable state, Closure Compiler JSDoc syntax, and DOM/XSS/a11y invariants."
---

# Frontend: Zero-NPM Vanilla ES6 & MVU

Use this skill whenever creating or editing files under `web/` (or `src/main/resources/ui/`). Optimized so code passes **Closure Compiler (`lintWebJs`), W3C Nu HTML Validator, and Contract Tests on the first pass**.

## 1. Architecture Rules (Humble Shell + 4-Bucket State)

- **Zero NPM / Zero Bundlers / Zero CDNs:** Native `<script type="module">` ES6 `import`/`export` only. Never create `package.json` or `node_modules`.
- **Single Domain Authority:** If a backend exists, never duplicate domain rules in JS; render server-projected state (`QUEUED | RUNNING | SUCCEEDED | FAILED | CANCELLED`) and map actions 1:1 to backend endpoints.
- **Web Platform First (Evict Layout State to HTML/CSS):** Use native `<dialog>.showModal()`, `<details>`/`<summary>`, CSS Grid, `@container`, `:has()`, and CSS custom properties (`--col-w`) so JS never tracks layout/accordion/backdrop state.
- **Humble Shell Split:**
  - `web/core/` — Pure `(state, event) -> { state, effects }` with **Page-Scoped Models** (switching pages destroys previous page's ephemeral state) + pure derived `viewModel(state)` selectors (never store derived counts/filters/visibility). **Zero** `window`, `document`, `fetch`, `localStorage`, `Date.now()`.
  - `web/shell/` — Humble Renderer holding a single immutable `state` ref, swapping it on `update`, executing `effects`, and projecting `viewModel` via scoped idempotent renders + container-level event delegation (`e.target.closest(...)`). **Never mutate the DOM inside event handlers** — handlers only dispatch events.
- **4-Bucket Placement:** Native layout → HTML/CSS; Shareable navigation/filters/sort → URL (`RouterPort`); User prefs (column widths, theme, interval) → orthogonal versioned `UiPrefs` (`StoragePort`); Ephemeral overlays/drafts/`RemoteData` → scoped inside the active Page/Statechart variant.

## 2. First-Pass-Green Closure JSDoc Cheat-Sheet

Closure Compiler rejects TypeScript JSDoc syntax (`JSC_TYPE_PARSE_ERROR`). Always use **Closure syntax**:
- Array: `!Array<string>` *(never `string[]`)*
- Map: `!Object<string, string>` *(never `Record<string, string>`)*
- Nullable: `?number` or `(string|null)`
- Optional param: `@param {string=} name`
- Optional object field: `{{ timeoutSeconds: (number|undefined) }=}` *(never `timeoutSeconds?: number`)*
- Callback: `function(!ApiError): void` *(never `(e: ApiError) => void`)*
- Typedefs: attach each `@typedef` to its own `export let TypeName;` declaration; use `kind: string` (Closure does not support TS string-literal union types like `'loading' | 'ready'`).
- DOM: `document.getElementById` returns `?Element`; narrow `event.target instanceof Node` before DOM methods.

## 3. DOM, Security & Verification Invariants

- Prefer `textContent`; wrap any HTML interpolation in `escapeHtml(...)`.
- Never use `window.alert()` or `window.confirm()`; use non-blocking toasts and `<dialog>`.
- Keep every `DOM_IDS` entry synced with `index.html` and every CSS `var(--*)` declared in `:root`.
- **Ring 0 verification (after every JS edit):** `./gradlew lintWebJs unitTest --tests "*Contract*" -q --console=plain`.
