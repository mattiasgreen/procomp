# Changelog

## [0.3.0](https://github.com/mattiasgreen/procomp/compare/v0.2.0...v0.3.0) (2026-12-08)


### Features

* **memory:** tune launcher JVM flags, show Private/Host memory, and add Run GC ([3bb50f3](https://github.com/mattiasgreen/procomp/commit/3bb50f3dddc06ffca00be971daae3ff73b75bef8))
* **memory:** tune launcher JVM flags, show Private/Host memory, and add Run GC ([9547b48](https://github.com/mattiasgreen/procomp/commit/9547b4824b02ff79db4342224cd51610c73b8989))
* **process:** separate orthogonal Lifecycle State and Health Status with two-column CLI and Web UI ([2bd29f2](https://github.com/mattiasgreen/procomp/commit/2bd29f2b69ec7b0856573ec1d9ffa1f805141d3c))
* **process:** separate orthogonal Lifecycle State and Health Status with two-column CLI and Web UI ([ce38d92](https://github.com/mattiasgreen/procomp/commit/ce38d92939e1ad6ea9fc2f8004473ce4b26ec52a))
* **web-ui:** embed build commit/timestamp in jar header and ignore lingering dead-PID sockets ([b9be5e9](https://github.com/mattiasgreen/procomp/commit/b9be5e9f0c962b52d1de4444b3ea8fac62a2117c))
* **web-ui:** embed build commit/timestamp in jar header and ignore lingering dead-PID sockets ([78d15ec](https://github.com/mattiasgreen/procomp/commit/78d15ec43df4caa6296186c4d9d338ccb45ee9d4))


### Bug Fixes

* **build:** detect newer pre-built Artifact after a failed Build Run ([938f23e](https://github.com/mattiasgreen/procomp/commit/938f23e9460995453b33707c2c691a2635545df7))
* **build:** detect newer pre-built Artifact after a failed Build Run ([6ad1dce](https://github.com/mattiasgreen/procomp/commit/6ad1dce5a77e4e2ac08bb6f78d84e0cbe4b531a7))
* **discovery:** model DiscoveryEvidence sum type and fall through from dead managed records to live listeners ([801a951](https://github.com/mattiasgreen/procomp/commit/801a951ab87824f18c73e5f866644f197bbb6c5c))
* **discovery:** model DiscoveryEvidence sum type and fall through from dead managed records to live listeners ([0ff63d6](https://github.com/mattiasgreen/procomp/commit/0ff63d632265ab0c0287e0e5345143c45ddf2074))
* **web-ui:** eliminate bulk action spinner/refresh races and add lightweight operations polling ([2729c61](https://github.com/mattiasgreen/procomp/commit/2729c6104f402759aaac10c994bc68d72acb4df8))
* **web-ui:** eliminate bulk action spinner/refresh races and add lightweight operations polling ([8c3ffc7](https://github.com/mattiasgreen/procomp/commit/8c3ffc78a2fcfc490681c78b80f58e0535b38f0c))
* **web-ui:** make estate Git projection one-way so Refresh Git updates hydrated pills ([fb5886e](https://github.com/mattiasgreen/procomp/commit/fb5886e9d1c16407a8724fe5d76246eaf46fd2d2))
* **web-ui:** make estate Git projection one-way so Refresh Git updates hydrated pills ([8acab2c](https://github.com/mattiasgreen/procomp/commit/8acab2c4df2cc71e1cf8c062ce3f2304df84aa86))


### Performance Improvements

* **refresh:** optimize Discovery probes and split Service status from Git refresh ([20030ca](https://github.com/mattiasgreen/procomp/commit/20030ca6985f1855cba7b739c48eac7a50951233))
* **refresh:** optimize Discovery probes and split Service status from Git refresh ([5421ccd](https://github.com/mattiasgreen/procomp/commit/5421ccd7e45e583c9a00b2ec1c3b2c1458324adb))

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
