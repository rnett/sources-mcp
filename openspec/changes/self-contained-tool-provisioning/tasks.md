## Implementation Sequence

The tasks are grouped into phases. Each phase must be verified before proceeding to the next.

> Sequencing: this change is the ROOT of the unified no-tiers program. It is the prerequisite for `build-provenance-supplement`, which builds on the `DependencyAnalyzer` configuration plumbing (`DependencyAnalyzer.kt` `findManagedFiles`/`analyze`) and the `DependencyRequestOptions` data class introduced here; the dependency is declared in `build-provenance-supplement/.openspec.yaml` `depends_on`. This change collapses the previous `self-contained-pip-and-dev-scope-foundations` and `self-contained-inspectors` changes; all five helper tools are provisioned lazily and nothing is bundled into the `shadowJar`. The existing `TestToolchains.kt` probes (go, python-inspector, npm, cargo, bazel, buildozer, composer, nuget-inspector, mix_sbom, bombom, dart) gate integration tests with `assumeTrue` SKIP semantics and MUST be kept; this change adds mocked-HTTP provisioning probes for all five helpers, still SKIP-not-FAIL.

## 1. ToolCatalog + ORT PATH Augmentation Shim

- [ ] 1.1 Define `ToolId` (PYTHON_INSPECTOR, NU_GET_INSPECTOR, MIX_SBOM, BOMBOM, BUILD_OZER) and the `ToolCatalog` asset table (version, os-arch asset names, SHA256, size, license, archive type) seeded from `BLOCKED-NOTES.md`. `python-inspector` is pinned to 0.15.2 (py3-none-any wheel, ~103KB, satisfies ORT's `[0.9.2,)` requirement); `nuget-inspector` v0.10.0; `mix_sbom` v0.10.0; `bombom` v1.1.1 (Linux-only); `buildozer` buildtools v8.x.
- [ ] 1.2 Unit test: the catalog maps every supported os-arch to an asset entry for each tool; unknown os-arch is rejected.
- [ ] 1.3 **Remove bundling**: delete the `python-inspector` wheel resource from the `shadowJar` resources (build.gradle.kts:228-235) and remove the startup extraction service / `cas/tools/python-inspector` extraction code path if present. All five tools now flow exclusively through `ToolProvisioner`; the `shadowJar` delta is +0MB.

## 2. ToolProvisioner Implementation

- [ ] 2.1 Implement `ensure()`: CAS hit → PATH probe (timed `waitFor(60s)` + `destroyForcibly()`, `Dispatchers.IO`) → double-checked lock → allowlisted download → SHA256 verify → temp + atomic move into `cas/tools/<tool>/<version>/<os-arch>` (#18/#21/#15/#24).
- [ ] 2.2 Per-tool file lock via `FileLockManager` keyed by `cas/tools/<tool>/<tool>.lock`; double-check existence under the lock (idempotent concurrent `ensure()`).
- [ ] 2.3 Allowlist host validation (`github.com`, `objects.githubusercontent.com`, `files.pythonhosted.org`, `pypi.org`, `storage.googleapis.com`) + offline hint error; SHA256 mismatch deletes the temp artifact and fails path-free (#24).
- [ ] 2.4 OS matrix special-casing: bombom Linux-only unsupported-platform error; mix_sbom per-OS Burrito names; nuget-inspector tar.gz extraction with `isFile` guard; buildozer Go fallback semantics (lazy only when Bazel needs MODULE.bazel overrides); python-inspector py3-none-any wheel extraction with `isFile` guard.
- [ ] 2.5 Bounded resolved-path cache (maxSize = 16 LRU, TTL 24h) (#30).

## 3. DependencyAnalyzer Integration (PATH Prepend)

- [ ] 3.1 Wire `ToolProvisioner` into `DependencyAnalyzer` at the wiring point (`DependencyAnalyzer.kt:173-178`, `supportedPackageManagers()` / `findProjectManagedFiles` path): before `Analyzer.findManagedFiles`/`analyze` runs, `ensure()` the five helpers and prepend the provisioned `cas/tools/<tool>/<version>/<os-arch>` directories to the `PATH` entry of the environment map passed to ORT's `PackageManager`/`ProcessCapture` (mutate the per-call env map, never the global `PATH`).
- [ ] 3.2 Server bootstrap wiring per the Server Bootstrap Rule (#13) — register the provisioning seam in `SourcesMcpServer.connect` or cover it with an MCP-protocol integration test.

## 4. Analyzer Configuration Plumbing + Dev-Scope Fixtures

- [ ] 4.1 Refactor `DependencyAnalyzer` Configuration Passthrough: accept the caller's `AnalyzerConfiguration` and a single shared `RepositoryConfiguration` instance; derive `RepositoryConfiguration` once from the provided `AnalyzerConfiguration`'s excludes/includes and pass the same instance to BOTH `findManagedFiles` and `analyze` (Invariant #29). Remove the hard-coded `Analyzer(AnalyzerConfiguration())` and `RepositoryConfiguration()` in `findProjectManagedFiles` (`DependencyAnalyzer.kt:164-168`).
- [ ] 4.2 Implement `analyzeSetupPyInsecurely` flag on `DependencyRequestOptions` (default `false`), mapped via `withPackageManagerOption("PIP", "analyzeSetupPyInsecurely", ...)` in `DependencyAnalyzer`; reject (path-free) any project requiring `setup.py` resolution when the flag is `false`.
- [ ] 4.3 Verify Single-Scan Invariant (both paths): test that `findManagedFiles` is called exactly once per synchronization request, including when `check_dependencies` (via `resolveManagedFilesCached` / `BoundedLruCache`) precedes `sync` and when `sync` calls `analyzeDependencies` directly.
- [ ] 4.4 Implement Dev-Scope Pattern Table (NPM: `devDependencies`; Gradle: `test*`/`developmentOnly`/`testFixtures*`; Maven: `test`/`provided`/`system`; Pip: no named scope — extras/markers only) and create multi-ecosystem fixtures (NPM, Gradle, Maven) plus a Pip extras/markers fixture; verify dev-scope isolation behavior.

## 5. CasGarbageCollector Roots + Unit Tests

- [ ] 5.1 `CasGarbageCollector`: treat `cas/tools` as GC roots (add tools entries to the reference set / skip the subtree), keeping N versions per tool (e.g., 2); never delete the tools tree wholesale.
- [ ] 5.2 Unit tests: allowlist enforcement, checksum failure cleanup, timeout + `destroyForcibly`, cancellation propagation, and concurrency limiter enforcement (#14/#20).

## 6. TestToolchains Mocked-HTTP Probes

- [ ] 6.1 Add mocked-HTTP provisioning probes for python-inspector/nuget-inspector/mix_sbom/bombom/buildozer using SKIP-not-FAIL gating (`assumeTrue`), mirroring the existing probes in `TestToolchains.kt:13-91`.

## 7. Tool Metadata Sync

- [ ] 7.1 Update `docs/tools/*.md` and run `./gradlew :updateToolsList` after any tool-description changes (AGENTS.md Tool Metadata mandate).

## 8. Spec Delta + Validation

- [ ] 8.1 Finalize `specs/tools/spec.md` (lazy provisioning) and `specs/dependency-analysis/spec.md` (single-scan, secure `analyzeSetupPyInsecurely`, dev-scope mapping) deltas; run `openspec validate self-contained-tool-provisioning`.
- [ ] 8.2 Run `openspec validate build-provenance-supplement` (its `depends_on` now points here) and `./gradlew test integrationTest` to ensure no regressions.
