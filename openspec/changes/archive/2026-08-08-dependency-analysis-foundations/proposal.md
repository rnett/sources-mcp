# Proposal: Dependency analysis foundations — options and configuration plumbing

## Why

The dependency-analysis options and configuration plumbing — the `DependencyRequestOptions` data class, the single shared `RepositoryConfiguration`/`AnalyzerConfiguration` passthrough, secure-by-default `setup.py` analysis, and the `SourcesViewService` options passthrough — was previously owned by the `self-contained-tool-provisioning` change, which is BLOCKED on upstream ORT tool-resolution support (oss-review-toolkit/ort#12279). That blocked change was gating independent work that does not depend on tool provisioning at all.

This change splits that already-landed plumbing out of the blocked change into a tiny, UNBLOCKED foundation so that `build-provenance-supplement` Phase 1 — and any other consumer — can proceed without waiting on ort#12279.

## What Changes

This change documents/owns plumbing that is **already implemented in committed production code**; it is a spec/ownership reorganization, not new implementation. It comprises four requirements (all declared ADDED relative to the main `dependency-analysis` spec, whose 495-line document records none of this plumbing):

1. **Dependency Analysis Options** — `DependencyRequestOptions` data class (`excludes`, `includes`, `analyzeSetupPyInsecurely = false`, `packageManagerOptions = emptyMap()`), threaded through `DependencyAnalyzer.analyzeDependencies` and `SourcesViewService.sync` (`DependencyRequestOptions.kt:6-10`).
2. **Single Shared Repository/Analyzer Configuration** — a single `RepositoryConfiguration` derived once from `excludes`/`includes` and passed to BOTH `findManagedFiles` and `analyze` (single-scan, Invariant #29; `DependencyAnalyzer.kt:105-113,206-213`).
3. **Secure-by-Default Setup.py Analysis** — `analyzeSetupPyInsecurely` defaults to `false`; secure mode rejects `setup.py` resolution with path-free `SetupPyResolutionRejected`; opt-in maps via `withPackageManagerOption("PIP", "analyzeSetupPyInsecurely", ...)` (`DependencyAnalyzer.kt:30-32,97-103,148-164`).
4. **View Service Options Passthrough** — `SourcesViewService.sync` accepts `DependencyRequestOptions` and passes it through to `DependencyAnalyzer.analyzeDependencies` (`SourcesViewService.kt:81,97`).

Exact source:line citations are recorded in `design.md`.

## Impact / Sequencing

- This is the UNBLOCKED root prerequisite: `build-provenance-supplement.depends_on` becomes `[dependency-analysis-foundations]`, and `self-contained-tool-provisioning.depends_on` becomes `[dependency-analysis-foundations]`.
- Previously this plumbing lived in the blocked `self-contained-tool-provisioning` change and has been moved here, so `self-contained-tool-provisioning` is now the pure tool-provisioning feature and `build-provenance-supplement` is decoupled from that blocked feature while depending on this foundation.
- No ORT dependency. Not blocked. No source/build files are modified by this change.

## Capabilities

### New Capabilities

- `dependency-analysis` (foundation): `DependencyRequestOptions` options threading, the single shared `RepositoryConfiguration`/`AnalyzerConfiguration` passthrough, secure-by-default `setup.py` analysis, and the `SourcesViewService` options passthrough.
