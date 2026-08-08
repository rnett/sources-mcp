# Design: Dependency analysis foundations — options and configuration plumbing

## Context

This change owns dependency-analysis plumbing that is **already landed, committed, and compiling** in production code. It was previously owned by (and split out of) the blocked `self-contained-tool-provisioning` change. This is a spec/ownership reorganization, not new implementation: the code below is cited as ground truth and the change simply documents/owns it so that unblocked consumers (`build-provenance-supplement` Phase 1) and the tool-provisioning feature can depend on it without waiting on the blocked change (oss-review-toolkit/ort#12279).

## Decisions

### Data-Class-for-Parameters: `DependencyRequestOptions`

The caller-facing analysis options are a single data class rather than a growing parameter list, to avoid boolean blindness and to allow additive flags without breaking call sites. Exact signature (`DependencyRequestOptions.kt:6-10`):

```kotlin
data class DependencyRequestOptions(
    val excludes: Excludes = Excludes(),
    val includes: Includes = Includes.EMPTY,
    val analyzeSetupPyInsecurely: Boolean = false,
    val packageManagerOptions: Map<String, Map<String, String>> = emptyMap()
)
```

It is threaded through `DependencyAnalyzer.analyzeDependencies(... options: DependencyRequestOptions = DependencyRequestOptions())` (`DependencyAnalyzer.kt:77-81`) and `SourcesViewService.sync(projectRoot: Path, scopes: Set<String> = emptySet(), mode: SyncMode = SyncMode.CACHED, options: DependencyRequestOptions = DependencyRequestOptions())` (`SourcesViewService.kt:77-82`).

### Single Shared Repository/Analyzer Configuration (Invariant #29)

A single `RepositoryConfiguration` is derived ONCE from the caller's `excludes`/`includes` and the same instance is passed to BOTH managed-file discovery and analysis, so the same scope decision applies to both (Invariant #29 single-scan). It is constructed at `DependencyAnalyzer.kt:105-113`:

```kotlin
val repositoryConfiguration = RepositoryConfiguration(
    excludes = options.excludes,
    includes = options.includes,
)
```

forwarded to `findProjectManagedFiles(projectRoot, repositoryConfiguration)` at `DependencyAnalyzer.kt:113`, which passes it to `Analyzer(AnalyzerConfiguration()).findManagedFiles(..., repositoryConfiguration = repositoryConfiguration)` at `DependencyAnalyzer.kt:206-213`. The flow of excludes/includes is `DependencyRequestOptions.excludes/includes -> RepositoryConfiguration` (spec-parity, Invariant #27). The caller-provided analysis path MUST NOT instantiate a default `RepositoryConfiguration()` — it must be derived once from the caller's `excludes`/`includes` — but a base `AnalyzerConfiguration()` MAY be instantiated and then overlaid from `options.packageManagerOptions`/`options.analyzeSetupPyInsecurely` (`DependencyAnalyzer.kt:91-103`).

### Secure-by-Default Setup.py Analysis (Invariant #24)

Running `setup.py` is inherently insecure. `analyzeSetupPyInsecurely` on `DependencyRequestOptions` defaults to `false` (secure). ORT's `PipConfig` default is `true`; this overrides it at our boundary:

- When `false`, a project requiring `setup.py` resolution is rejected with path-free `SetupPyResolutionRejected` via the rejection gate at `DependencyAnalyzer.kt:148-164` (early-return at `:152` when the flag is `true`, throws `SetupPyResolutionRejected` at `:162`). `SetupPyResolutionRejected` is a sealed subtype of `ProjectAnalysisException` (`DependencyAnalyzer.kt:26-33`), path-free (Invariant #24).
- When `true`, mapped via `analyzerConfig.withPackageManagerOption("PIP", "analyzeSetupPyInsecurely", options.analyzeSetupPyInsecurely.toString())` at `DependencyAnalyzer.kt:97-103`.

### View Service Options Passthrough

`SourcesViewService.sync` accepts `DependencyRequestOptions` (default `DependencyRequestOptions()`) at `SourcesViewService.kt:81` and forwards it to `dependencyAnalyzer.analyzeDependencies(projectRoot, options = options)` at `SourcesViewService.kt:95-97`, so analysis options reach the analyzer unchanged.

## Already-Landed Status

All of the above exists in committed, compiling production code (`DependencyRequestOptions.kt`, `DependencyAnalyzer.kt`, `SourcesViewService.kt`); no new implementation is performed by this change. The spec delta (`specs/dependency-analysis/spec.md`) declares the new requirements as ADDED relative to the main `dependency-analysis` spec (which documents none of this plumbing). This change does not modify any source/build files.
