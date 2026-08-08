# Design: Self-contained tool provisioning — unified lazy CAS

## Context

ORT 92.0.0 (`gradle/libs.versions.toml:32`) resolves 29 active package managers (after the `Unmanaged` filter in `DependencyAnalyzer.supportedPackageManagers()`, `DependencyAnalyzer.kt:177-178`). Five helper binaries are external to the JVM and are not guaranteed on the host: `python-inspector` (Pip), `nuget-inspector` (NuGet), `mix_sbom` (Mix), `bombom` (Rebar3), and `buildozer` (Bazel). ORT has no auto-download for these five and no tool-path knob in `AnalyzerConfiguration`.

This change collapses the previous `self-contained-pip-and-dev-scope-foundations` (Phase 1: bundled `python-inspector`) and `self-contained-inspectors` (Phase 2: lazy CAS for the other four) changes into a single unified change. Per the user decision all five tools are provisioned lazily through one `ToolProvisioner` + `ToolCatalog`; bundling is removed entirely. The analyzer plumbing and dev-scope work from the foundations change is folded in unchanged, because it is prerequisite surface for `build-provenance-supplement` (which declares `depends_on: [self-contained-tool-provisioning]`).

## Goals / Non-Goals

**Goals:**
- Make Pip, NuGet, Mix, Rebar3, and Bazel self-contained on first use without bundling any native binary.
- Provide a single verified, atomic, race-free provisioning path (allowlisted host, SHA256, file lock) shared by all five helpers.
- Rely on ORT as much as possible: version check (`getVersionRequirement`), `PATH` lookup, the `python-inspector` double-run, and `requireSuccess` stay in ORT; the custom layer only augments `PATH` before ORT runs.
- Keep the `shadowJar` at ~+0MB and the repository vendor-free (#31).
- Restore the single-scan invariant (#29) via `AnalyzerConfiguration`/`RepositoryConfiguration` passthrough, and make `analyzeSetupPyInsecurely` secure-by-default.
- Root the `cas/tools` tree in `CasGarbageCollector` so provisioned binaries are retained and bounded.

**Non-Goals:**
- Bundling any native toolchain (go, cargo, node, …) — still documented `setup-*` prerequisites; includes `python-inspector`.
- Modifying ORT.
- Adding MCP tool parameters for provisioning.
- Implementing "Synthetic Scopes" (deferred to `build-provenance-supplement`).
- Modifying the core CAS storage format.

## Decisions

### ORT Reliance (what ORT already does vs the custom layer)

ORT already owns everything around binary invocation; the custom layer is PATH augmentation only:

| Concern | Owner | Details |
|---|---|---|
| Version checking | ORT | `CommandLineTool.getVersionRequirement()` per helper (e.g. `python-inspector` `[0.9.2,)`, `PythonInspector.kt:47-50`) |
| `PATH` lookup | ORT | `isInPath` uses `Os.getPathFromEnvironment` (`CommandLineTool.kt:33-123`) |
| Double-run | ORT | `python-inspector` runs twice per definition file (binary + `--prefer-source`, `Pip.kt:117-149`) |
| Failure contract | ORT | `ProcessCapture.requireSuccess` turns a missing binary into a hard analysis failure |
| Auto-bootstrap | ORT (Pub only) | `flutter` via `ortToolsDirectory` — not applicable to our five helpers |
| **Provisioning / PATH augmentation** | **Custom** | `ToolProvisioner.ensure()` puts each helper on `PATH` before `Analyzer.findManagedFiles`/`analyze` runs |

Because ORT locates helpers exclusively through the process environment, prepending the provisioned `cas/tools/<tool>/<version>/<os-arch>` directories to the `PATH` env map seen by ORT's `ProcessCapture` is sufficient — ORT then finds, version-checks, and runs the binary exactly as if it were installed system-wide. The `PATH` env map is mutated per analysis call (the map handed to the `PackageManager`), never the global `PATH`.

### ToolCatalog Asset Map

The catalog is the single source of truth for versions, asset names, sizes, licenses, archive types, and SHA256 hashes:

| Tool | Version | OS/arch assets | Size | License | Runtime deps | ORT call site |
|---|---|---|---|---|---|---|
| python-inspector | 0.15.2 (satisfies ORT `[0.9.2,)`) | py3-none-any wheel | ~103KB | Apache-2.0 | Python 3.x | `PythonInspector.kt:47-50` |
| nuget-inspector | v0.10.0 | linux-arm64, linux-x64, osx-arm64, osx-x64, win-x64 (tar.gz) | 36.5–40.2MB each | Apache-2.0 AND MIT | self-contained .NET (no runtime) | `NuGetInspector.kt:39` |
| mix_sbom | v0.10.0 | Burrito per-OS: Linux ARM64/X64, macOS ARM64/X64, Windows X64 | Linux 15.6–16.1, macOS 10.0, Win 22.0 MB | BSD-3-Clause | self-contained Erlang (Burrito) | `MixSbomCommand.kt:27` |
| bombom | v1.1.1 | Linux amd64/arm64 only (.bin) | 56.9–57.8 MB | Apache-2.0 | self-contained OTP + rebar3 (musl) | `BombomCommand.kt:27` |
| buildozer | buildtools v8.x (v8.5.1) | 8 OS/arch static binaries | 7.0–7.7 MB | Apache-2.0 | Go static, none | `Bazel.kt:142-146` (`BuildozerCommand`), `Bazel.kt:290-356` |

Evidence: `NuGetInspector.kt:39`, `MixSbomCommand.kt:27`, `BombomCommand.kt:27`, `Bazel.kt:142-146,290-356`, `PythonInspector.kt:47-50`, `TestToolchains.kt:13-91` (probes), `gradle/libs.versions.toml:32`, GitHub release API (2026-08-07: aboutcode-org/nuget-inspector v0.10.0; erlef/mix_sbom v0.10.0; erlef/bombom 1.1.1; bazelbuild/buildtools v8.5.1). See `BLOCKED-NOTES.md` for the preserved research highlights (~29-PM matrix, release-asset verification). Exact asset names and SHA256 hashes are pinned per-version in the catalog at implementation time (asset naming may change between releases).

### `ensure()` Contract

`ToolProvisioner.ensure(toolId: ToolId): Path` returns the path to a verified binary, resolving in priority order:
1. `cas/tools/<tool>/<version>/<os-arch>/<binary>` exists and passes the catalog SHA256 → return it.
2. System `PATH` probe (timed, `--version`/`--help`-style) succeeds → return it.
3. Provision: per-tool file lock → allowlisted download → SHA256 verify → temp + atomic move → return it.

Failure (network, checksum mismatch, unsupported OS) → typed, path-free error with an offline hint (pre-place the binary at the expected `cas/tools` path or on `PATH`).

### Lock / Download / Verify / Move Flow

1. PATH probe: `ProcessBuilder` wrapped in `withContext(Dispatchers.IO)` (#21), timed `waitFor(60s)` + `destroyForcibly()` on timeout (#18).
2. Acquire per-tool lock via `FileLockManager`, keyed by `cas/tools/<tool>/<tool>.lock`.
3. Double-check existence under the lock (idempotency for concurrent `ensure()` calls).
4. Download to a temp dir adjacent to the target; the host MUST match the allowlist (`github.com`, `objects.githubusercontent.com`, `files.pythonhosted.org`, `pypi.org`, `storage.googleapis.com`); anything else is rejected.
5. SHA256 verify against the catalog hash; mismatch → delete temp and fail path-free (#24).
6. Publish with temp dir + `atomicMoveIfAbsent`; all `createDirectories()` calls live inside the `try-catch-finally` that also cleans up on failure (#15).
7. Release the lock; return the binary path.

### Analyzer Integration Point (PATH prepend)

`DependencyAnalyzer` is the single wiring point (`DependencyAnalyzer.kt:173-178` — `supportedPackageManagers()` and the `findProjectManagedFiles` path). Before any `Analyzer.findManagedFiles`/`analyze` call runs, `DependencyAnalyzer` invokes `ToolProvisioner.ensure()` for each of the five helpers that is reachable from the project (all five are provisioned unconditionally on the analysis path — the catalog is small and `ensure()` is a cheap CAS/PATH probe when already present), then prepends the returned directories to the `PATH` entry of the environment map passed to ORT's `PackageManager`/`ProcessCapture`. The global `PATH` is never mutated; the augmentation is scoped to the analysis call. Invariant #13: the provisioning seam is wired in the server bootstrap (`SourcesMcpServer.connect`) or covered by an MCP-protocol integration test.

### Analyzer Configuration Passthrough (Invariants #27, #29)

ORT 92 threads both `config.excludes`/`config.includes` and `RepositoryConfiguration` through `Analyzer.findManagedFiles` and `Analyzer.analyze`. `RepositoryConfiguration` carries the project-level excludes/includes/paths/options and MUST be shared between the two calls so the same scope-filtering decision applies to discovery and resolution (Invariant #29).

`DependencyAnalyzer` SHALL accept the `repositoryConfiguration` as an explicit parameter (or derive it once from the supplied `AnalyzerConfiguration`'s `excludes`/`includes` via the same instance), and SHALL pass that same `RepositoryConfiguration` instance to BOTH `findManagedFiles` and `analyze`. It MUST NOT instantiate default `RepositoryConfiguration()`/`AnalyzerConfiguration()` objects internally (`DependencyAnalyzer.kt` `findProjectManagedFiles` currently does this and SHALL be removed). The flow of excludes/includes is `DependencyRequestOptions.excludes/includes -> AnalyzerConfiguration -> RepositoryConfiguration` (shared instance).

### Secure Setup.py Analysis (Invariant #24)

Running `setup.py` is inherently insecure. The `analyzeSetupPyInsecurely` option SHALL be defined on `DependencyRequestOptions`, defaulting to `false` (secure). `DependencyAnalyzer` SHALL map it to the ORT PIP package-manager option via `withPackageManagerOption("PIP", "analyzeSetupPyInsecurely", ...)`. ORT's `PipConfig` default is `true`; this change overrides that default to `false` at our `DependencyRequestOptions` boundary so secure-by-default is enforced without trusting ORT's built-in default.

- If `false` (default), and a project requires `setup.py` execution for dependency resolution, the analyzer SHALL reject it with a path-free typed error (a `ProjectAnalysisException` subclass / `ProjectAnalysisFailedException` mapping to the `ANALYSIS_FAILED` MCP error code), and SHALL NOT execute arbitrary Python.
- If `true`, the analyzer proceeds, acknowledging the risk.

### Dev-Scope Pattern Mapping

To unify "dev-scope" filtering, the system documents and uses this standardized pattern table for ecosystems with a stable named dev scope:
- **NPM**: `devDependencies`
- **Gradle**: `testImplementation`, `testRuntimeOnly`, `testCompile` (and variants), `developmentOnly`, `testFixtures*`
- **Maven**: `test` (and `provided`/`system` by convention)
- **Pip**: **No stable named dev scope.** Pip dev handling is via `python-inspector` markers/extras, not a named scope; it cannot be claimed as a verifiable dev-scope isolation target in this table.

The table drives agent-side filtering and test fixtures for NPM, Gradle, and Maven. Pip fixtures target explicit extras/markers rather than a named dev scope.

### Concurrency & Cancellation (#14, #20, #25)

- Concurrent `ensure()` calls for the same tool serialize on the file lock; different tools proceed in parallel bounded by `Semaphore(parallelism)` (or `chunked(limit)` + `flatMapMerge(limit)`), with a test proving the limit is enforced (#14/#20).
- Every `ProcessBuilder`/HTTP call runs under `withContext(Dispatchers.IO)` (#21) with timed `waitFor` + `destroyForcibly` (#18).
- Every `catch (Exception)` re-throws `CancellationException` (#25); cancelled downloads clean up their temp artifacts.

### Cache Boundedness & GC Roots (#30)

- In-memory resolved-path cache: bounded LRU `maxSize = 16`, TTL 24h (Invariant #30).
- On-disk `cas/tools` tree bounded by GC: `CasGarbageCollector` retains up to N versions per tool (e.g., 2) and adds the `cas/tools` entries to its reference set so they are never treated as unreferenced candidates (mirroring the views-manifest reference flow in `CasGarbageCollector.collectUnderBarrier`); the tools tree itself is never deleted wholesale.

### Manifest Guard (#17)

Any catalog/sidecar data read from disk that controls `Path.of`/`Files.list` MUST be validated first: reject UNC paths, absolute-path escapes, control characters, and enforce length limits — same raw-string validation as `CasGarbageCollector.referencedChildName`.

### OS Matrix Special-Casing

- **bombom**: Linux-only → on non-Linux, `ensure()` fails with a path-free unsupported-platform error, never downloads.
- **mix_sbom**: per-OS Burrito asset naming (`mix_sbom_Linux_X64`, `mix_sbom_macOS_X64`, `mix_sbom_Windows_X64.exe`).
- **nuget-inspector**: tar.gz per OS — `isFile` guard before reading the extracted entry (Managed Files invariant); 5 assets map to os-arch.
- **buildozer**: Go static binary; provision lazily only when Bazel analysis actually invokes it (MODULE.bazel overrides, `Bazel.kt:290-356`); lockfile-only resolution works without it.
- **python-inspector**: py3-none-any wheel (pure Python, any OS/arch) — unzip/extract with an `isFile` guard; Python 3.x interpreter itself remains a documented base prerequisite (CI uses `setup-python`).

### Error Sanitization (#24)

All client-visible errors are path-free; full paths appear only in server-side logs. Provisioning failures carry an offline hint naming the tool and the expected `cas/tools` location (relative), never an absolute filesystem path.

## Risks / Trade-offs

- **First-use network dependency** → offline hint + `PATH` fallback; a pre-seeded `cas/tools` tree works without network.
- **Version pinning** → the catalog pins exact versions; upgrades are coordinated with ORT's expected version ranges (`python-inspector` must stay inside `[0.9.2,)`).
- **Checksum maintenance** → hashes rotate with versions; SHA256 verification prevents tampering.
- **Windows packaging** → assets differ (tar.gz vs zip vs bare binary); the catalog stores per-asset archive type.
- **PATH-scoped augmentation** → the env-map mutation is per-analysis-call; concurrent analyses of different ecosystems are unaffected because each call gets its own env map.

## Invariants Respect

- **#13 Server Bootstrap Rule**: the provisioning seam is wired in the server bootstrap (`SourcesMcpServer.connect`) or covered by an MCP-protocol integration test.
- **#14/#20 Parallelism**: provisioning concurrency is bounded by `Semaphore`/`flatMapMerge` with an enforcing test; `chunked(N)` alone is insufficient.
- **#15 createDirectories Try-Scope**: all provisioning `createDirectories()` calls are inside the try-cleanup block.
- **#17 Manifest Guard**: on-disk catalog data is validated before filesystem use.
- **#18 Subprocess Timeout**: timed `waitFor(60s)` + `destroyForcibly()` on timeout.
- **#21 Coroutine Context**: all blocking calls wrapped in `withContext(Dispatchers.IO)`.
- **#24 Error Sanitization**: client-visible errors are path-free.
- **#25 Cancellation Propagation**: `CancellationException` re-thrown in every `catch`.
- **#27 Spec-Signature Parity**: all modified method signatures in the analysis service are reflected in the corresponding spec deltas.
- **#29 Single-Scan**: the lazy reconfiguration in `DependencyAnalyzer` is removed, ensuring only one `findManagedFiles` call per sync, sharing `RepositoryConfiguration` with `analyze`.
- **#30 Cache Boundedness**: resolved-path cache bounded (16 LRU / 24h TTL); on-disk tools tree bounded by GC retention.
- **#31 Vendor-Free Workspace**: no helper binaries are vendored into the repository (bundling removed); provisioning downloads to CAS at runtime.
