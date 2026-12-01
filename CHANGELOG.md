# Changelog

## [0.2.0](https://github.com/mattiasgreen/procomp/compare/v0.1.0...v0.2.0) (2026-12-01)


### Features

* **batch:** add bounded-parallel batch operations (`start`, `stop`, `restart`, `build`, `git`), `--profile`/`--all`/`--jobs` selectors, per-target `OperationCoordinator`, and scope-driven Web UI with mandatory bulk confirmation ([885e2aa](https://github.com/mattiasgreen/procomp/commit/885e2aa))
* **cli:** add `procomp restart` for managed Service processes ([36aa033](https://github.com/mattiasgreen/procomp/commit/36aa033))
* **cli:** add Bash recursive source installer, standalone `procomp.jar` launcher, and `procomp --version` ([22c0516](https://github.com/mattiasgreen/procomp/commit/22c0516), [952b94b](https://github.com/mattiasgreen/procomp/commit/952b94b))
* **diagnostics:** add always-on Diagnostic Log, OS Command Records, env provenance masking, and anonymized export (`procomp diag`) ([e122025](https://github.com/mattiasgreen/procomp/commit/e122025))
* **git:** add non-authoring Repository Git integration (CLI, Discovery, Git Runs, Web UI) and mandatory Git hooks management (`procomp git hooks`) ([8936416](https://github.com/mattiasgreen/procomp/commit/8936416), [54523b5](https://github.com/mattiasgreen/procomp/commit/54523b5))
* **release:** configure Maven Central publishing and `release-please` ([1855178](https://github.com/mattiasgreen/procomp/commit/1855178))
* **web-ui:** full-width responsive table, clickable pill action menus, inline `STALE` indicator, fullscreen Logs view, 40-service filtering, and generalized action progress strip ([cd56cd0](https://github.com/mattiasgreen/procomp/commit/cd56cd0), [0b1b16b](https://github.com/mattiasgreen/procomp/commit/0b1b16b), [c1ab0b8](https://github.com/mattiasgreen/procomp/commit/c1ab0b8))
* **build:** add zero-npm Google Closure Compiler `lintWebJs` Gradle task for `web/*.js` ([d364992](https://github.com/mattiasgreen/procomp/commit/d364992))


### Bug Fixes

* **platform:** improve Linux portability across process discovery and launcher shims ([421ae20](https://github.com/mattiasgreen/procomp/commit/421ae20))
* **process:** fix Service stop conflict handling ([36aa033](https://github.com/mattiasgreen/procomp/commit/36aa033))
* **web-ui:** fix select-all header checkbox filter helper and empty-state reset ([0652c7d](https://github.com/mattiasgreen/procomp/commit/0652c7d))
* **web-ui:** respect Auto-refresh off on `visibilitychange` and show server-truth `QUEUED`/`RUNNING` spinners for async bulk operations ([9a75bf2](https://github.com/mattiasgreen/procomp/commit/9a75bf2))
* **web-ui:** fix undefined `handleGatewayAction` on Gateway restart button and JS type mismatches ([d364992](https://github.com/mattiasgreen/procomp/commit/d364992))
