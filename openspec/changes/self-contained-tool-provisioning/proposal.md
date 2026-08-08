# Proposal: Self-contained tool provisioning — unified lazy CAS

## Why

ORT 92.0.0 (`gradle/libs.versions.toml:32`) resolves 29 active package managers (after the `Unmanaged` filter in `DependencyAnalyzer.supportedPackageManagers()`, `DependencyAnalyzer.kt:177-178`). Five of them rely on small, independently-distributed helper binaries that are not part of the JVM and are not guaranteed on the host: `python-inspector` (Pip), `nuget-inspector` (NuGet), `mix_sbom` (Mix), `bombom` (Rebar3), and `buildozer` (Bazel).

ORT 92 has **no auto-download** for these five helpers (`CommandLineTool.kt:33-123`): `isInPath` uses `Os.getPathFromEnvironment`, and every invocation runs via `ProcessCapture.requireSuccess`, so a missing binary fails the analysis. Only `Pub` auto-bootstraps `flutter` via `ortToolsDirectory`, and `AnalyzerConfiguration` has no tool-path knob to point at an alternate location. The base toolchains (go, cargo, node, …) are assumed present — they are documented `setup-*` prerequisites and out of scope here.

The earlier hybrid direction bundled only the small pure-wheel `python-inspector` (~0.1MB) into the `shadowJar` and lazily provisioned the remaining four helpers. A naive bundle of all 29 PMs' toolchains (~400MB) violates the Vendor-Free Workspace invariant (#31) and bloats the published `shadowJar`/`mavenPublishing` artifact. Per the user decision, this change **removes bundling entirely**: all five helpers are provisioned lazily through one unified `ToolProvisioner` + `ToolCatalog`. Bundling the pip wheel saves only ~0.1MB but adds a second, separate code path (startup extraction, CI `setup-python` gating) that must be maintained; unifying under one lazy provisioner with five catalog entries is cleaner, uniformly testable, and keeps the artifact at +0MB.

> **Trade-off summary (bundling decision):**
>
> | Option | shadowJar delta | Vendor-free (#31) | CI reliability | Verdict |
> |---|---|---|---|---|
> | Bundle all 29 PMs' toolchains | ~400MB (go 120–150MB, cargo 200–500MB, node 30–60MB, …) | Violated | Highest, but infeasible to sign/verify/maintain | Rejected |
> | Old Hybrid: bundle `python-inspector`; lazy CAS for the other 4 | ~+0.1MB | Preserved | High — two code paths (extraction + provisioning) | Rejected — user asked for all-lazy; second code path adds maintenance and CI surface |
> | **Full-Lazy (unified)**: all 5 via `ToolProvisioner` | **+0MB** | **Preserved — binaries live outside the repo, downloaded to CAS, bounded by GC (#30)** | **High — CAS hit → PATH probe → provision on first use; offline fails with a hint** | **Chosen** |

## What Changes

### 1. Unified Lazy Tool Provisioning (`ToolProvisioner` + `ToolCatalog`)
- **Five catalog entries**, one provisioning path: `python-inspector` (0.15.2 wheel, satisfies ORT's `[0.9.2,)` requirement), `nuget-inspector` (v0.10.0), `mix_sbom` (v0.10.0), `bombom` (v1.1.1), `buildozer` (buildtools v8.x).
- **`ensure(toolId)`** resolves each helper with the priority: (1) existing verified entry under `cas/tools/<tool>/<version>/<os-arch>`, (2) system `PATH` probe, (3) on-demand download from an allowlisted host with SHA256 verification and atomic publication into the CAS tools tree.
- **Provisioning flow**: PATH probe (timed, `Dispatchers.IO`) → per-tool file lock → allowlisted download → SHA256 verify → temp dir + atomic move into `cas/tools/<tool>/<version>/<os-arch>`. Failures delete the temp artifact and surface a path-free, typed error (Invariant #24).
- **Guardrails**: downloads/subprocesses wrapped in `withContext(Dispatchers.IO)` (#21), timed `waitFor(60s)` + `destroyForcibly()` (#18), bounded concurrency (#14/#20), `CancellationException` re-thrown (#25), on-disk catalog data validated before any filesystem operation (#17).
- **Offline hint**: when provisioning fails (network or non-allowlisted host), the error includes a hint to pre-place the binary at the expected `cas/tools` path or on `PATH`; analysis fails cleanly, never with a raw subprocess error.

### 2. ORT-Maximized Integration
- Provisioning is simply **ensuring the binary is on `PATH` before `Analyzer.findManagedFiles`/`analyze` runs**. ORT keeps doing version checking (`getVersionRequirement`), `PATH` lookup, the `python-inspector` double-run, and `requireSuccess` — we do not re-implement any of that.
- `DependencyAnalyzer` prepends the provisioned `cas/tools/<tool>/<version>/<os-arch>` directories to the `PATH` environment map seen by ORT's `ProcessCapture` (mutating the env map passed to the `PackageManager`, never the global `PATH`).

### 3. Analyzer Plumbing Fix (from the foundations change)
- **Configuration Passthrough**: `DependencyAnalyzer` accepts the caller's `RepositoryConfiguration` (derived once from `AnalyzerConfiguration`'s excludes/includes) and passes the same instance to both `findManagedFiles` and `analyze`, removing the hard-coded `RepositoryConfiguration()`/`AnalyzerConfiguration()` in `findProjectManagedFiles` (`DependencyAnalyzer.kt:164-168`).
- **Unified Scan**: the caller's `AnalyzerConfiguration` (including includes/excludes) is passed through to the ORT analysis, restoring the single-scan requirement (#29).
- **Secure Defaults**: `analyzeSetupPyInsecurely` becomes a `DependencyRequestOptions` flag, defaulting to `false` (secure), mapped to `AnalyzerConfiguration.withPackageManagerOption("PIP", "analyzeSetupPyInsecurely", ...)` via `DependencyAnalyzer`.

### 4. Dev-Scope Foundations (from the foundations change)
- **Pattern Table**: a documented mapping of common "dev" scope patterns across ecosystems (NPM, Gradle, Maven) for consistent filtering. Pip has no stable `devDependencies`-style named scope; Pip dev handling is via inspector markers/extras, not a named scope.
- **Fixtures**: standardized test fixtures for these ecosystems verifying that dev-scopes are correctly identified and isolated. Pip dev-scope isolation is verified only through explicit extras/markers fixtures, not through a named (non-existent) Pip scope.

## Scope

- **In scope**: the five helpers `python-inspector` (0.15.2), `nuget-inspector` (v0.10.0), `mix_sbom` (v0.10.0), `bombom` (v1.1.1), `buildozer` (buildtools v8.x); `ToolProvisioner` + `ToolCatalog`; `DependencyAnalyzer` PATH augmentation; analyzer configuration passthrough + secure `analyzeSetupPyInsecurely`; dev-scope pattern table + fixtures; GC roots for `cas/tools`; unit/integration tests; `docs/tools/*.md` metadata sync; `tools` and `dependency-analysis` spec deltas.
- **Out of scope**: bundling native toolchains (go, cargo, node, etc.) — those remain documented `setup-*` prerequisites; any other ecosystem tooling.

## Non-Goals

- No bundling of any native binary into the `shadowJar` (Vendor-Free #31 preserved) — including `python-inspector`.
- No modification of ORT itself.
- No new MCP tool arguments — provisioning is internal plumbing (the only new `DependencyRequestOptions` field is `analyzeSetupPyInsecurely`).
- No support beyond the five listed helpers.

## Capabilities

### New Capabilities
- `tool-provisioning`: Self-contained helper-tool provisioning — the `ensure()` contract, `cas/tools/<tool>/<version>/<os-arch>` layout, GC rooting, and offline behavior.

### Modified Capabilities
- `dependency-analysis`: ORT analysis provisions helper binaries on demand (Pip, NuGet, Mix, Rebar3, Bazel) instead of failing when they are absent from `PATH`; the caller's `AnalyzerConfiguration`/`RepositoryConfiguration` is threaded through the whole pipeline (single-scan, #29); `analyzeSetupPyInsecurely` defaults to secure (`false`).

## Impact

~+0MB to the `shadowJar` (nothing is bundled). First use of a helper downloads ~0.1–58MB into `cas/tools` (network required); subsequent uses are cache hits. The published artifact stays vendor-free (#31), and the CAS tools cache is bounded by garbage collection (N versions per tool, #30). The change is an internal infrastructure and plumbing update; it preserves existing MCP tool signatures but improves their correctness and stability, and adds the `analyzeSetupPyInsecurely` opt-in.
