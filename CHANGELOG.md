# Changelog

## [0.3.0](https://github.com/mattiasgreen/procomp/compare/v0.2.0...v0.3.0) (2026-12-04)


### Features

* **memory:** tune launcher JVM flags, show Private/Host memory, and add Run GC ([3bb50f3](https://github.com/mattiasgreen/procomp/commit/3bb50f3dddc06ffca00be971daae3ff73b75bef8))
* **memory:** tune launcher JVM flags, show Private/Host memory, and add Run GC ([9547b48](https://github.com/mattiasgreen/procomp/commit/9547b4824b02ff79db4342224cd51610c73b8989))
* **web-ui:** embed build commit/timestamp in jar header and ignore lingering dead-PID sockets ([b9be5e9](https://github.com/mattiasgreen/procomp/commit/b9be5e9f0c962b52d1de4444b3ea8fac62a2117c))
* **web-ui:** embed build commit/timestamp in jar header and ignore lingering dead-PID sockets ([78d15ec](https://github.com/mattiasgreen/procomp/commit/78d15ec43df4caa6296186c4d9d338ccb45ee9d4))


### Bug Fixes

* **build:** detect newer pre-built Artifact after a failed Build Run ([938f23e](https://github.com/mattiasgreen/procomp/commit/938f23e9460995453b33707c2c691a2635545df7))
* **build:** detect newer pre-built Artifact after a failed Build Run ([6ad1dce](https://github.com/mattiasgreen/procomp/commit/6ad1dce5a77e4e2ac08bb6f78d84e0cbe4b531a7))
* **web-ui:** eliminate bulk action spinner/refresh races and add lightweight operations polling ([2729c61](https://github.com/mattiasgreen/procomp/commit/2729c6104f402759aaac10c994bc68d72acb4df8))
* **web-ui:** eliminate bulk action spinner/refresh races and add lightweight operations polling ([8c3ffc7](https://github.com/mattiasgreen/procomp/commit/8c3ffc78a2fcfc490681c78b80f58e0535b38f0c))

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
