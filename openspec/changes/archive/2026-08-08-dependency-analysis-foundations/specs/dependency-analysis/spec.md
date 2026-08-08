# Dependency Analysis Spec

## Purpose

Foundational dependency-analysis options and configuration plumbing: a `DependencyRequestOptions` parameter data class, a single shared `RepositoryConfiguration`/`AnalyzerConfiguration` passthrough through the whole ORT analysis pipeline, secure-by-default `setup.py` analysis, and the view-service options passthrough. This change documents/owns plumbing that is already landed in committed production code.

## ADDED Requirements

### Requirement: Dependency Analysis Options (New)

The `DependencyAnalyzer` SHALL accept a `DependencyRequestOptions` data class parameter with the following fields and defaults (spec-parity, Invariant #27, matching `DependencyRequestOptions.kt:6-10`):

- `excludes: Excludes = Excludes()`
- `includes: Includes = Includes.EMPTY`
- `analyzeSetupPyInsecurely: Boolean = false`
- `packageManagerOptions: Map<String, Map<String, String>> = emptyMap()`

`DependencyAnalyzer.analyzeDependencies(projectRoot: Path, options: DependencyRequestOptions = DependencyRequestOptions(), force: Boolean = false)` SHALL thread these options through to ORT configuration (`DependencyAnalyzer.kt:77-81`), and `SourcesViewService.sync` SHALL accept and pass them through with the exact signature below (verbatim, `SourcesViewService.kt:77-82`):

```kotlin
suspend fun sync(
    projectRoot: Path,
    scopes: Set<String> = emptySet(),
    mode: SyncMode = SyncMode.CACHED,
    options: DependencyRequestOptions = DependencyRequestOptions(),
): SessionView
```

#### Scenario: Default options invoked

- **WHEN** `analyzeDependencies` or `sync` is invoked without an explicit `DependencyRequestOptions`
- **THEN** the default `DependencyRequestOptions()` is used with `analyzeSetupPyInsecurely = false` and empty `packageManagerOptions`.

#### Scenario: Options threaded through the pipeline

- **WHEN** a caller provides `DependencyRequestOptions` with `excludes`/`includes`/`packageManagerOptions`/`analyzeSetupPyInsecurely`
- **THEN** those values SHALL flow into the ORT analysis configuration used by `DependencyAnalyzer` via `SourcesViewService.sync`.

### Requirement: Single Shared Repository/Analyzer Configuration (New)

The `DependencyAnalyzer` SHALL derive a single shared `RepositoryConfiguration` ONCE from the caller's `DependencyRequestOptions.excludes`/`includes` and SHALL pass that same instance to BOTH managed-file discovery and analysis, so discovery and resolution apply identical include/exclude rules (Invariant #29 single-scan). The `RepositoryConfiguration` is constructed at `DependencyAnalyzer.kt:105-113` and forwarded to `findProjectManagedFiles` (`DependencyAnalyzer.kt:113`), which passes it to `Analyzer(AnalyzerConfiguration()).findManagedFiles(..., repositoryConfiguration = repositoryConfiguration)` (`DependencyAnalyzer.kt:206-213`); the same instance flows into `analyze` via `ManagedFileInfo.repositoryConfiguration`. The analyzer SHALL derive `RepositoryConfiguration` once from the caller's `excludes`/`includes`, with NO default `RepositoryConfiguration()` on the caller-provided analysis path; `AnalyzerConfiguration()` MAY be instantiated as a base object but is then overlaid from `options.packageManagerOptions`/`options.analyzeSetupPyInsecurely` (`DependencyAnalyzer.kt:91-103`). The flow of excludes/includes is `DependencyRequestOptions.excludes/includes -> RepositoryConfiguration`.

#### Scenario: Patterns passed to ORT scan

- **WHEN** the analyzer is invoked with specific `excludes`/`includes` patterns
- **THEN** these patterns SHALL be derived once into a single shared `RepositoryConfiguration` and reused for both `findManagedFiles` and `analyze`, ensuring a single-scan for the project root (Invariant #29).

### Requirement: Secure-by-Default Setup.py Analysis (New)

The system SHALL implement a secure-by-default policy for `setup.py` execution. The `analyzeSetupPyInsecurely` flag SHALL be defined on `DependencyRequestOptions` with a default value of `false` (secure), and SHALL be mapped by `DependencyAnalyzer` to the ORT PIP package-manager option via `withPackageManagerOption("PIP", "analyzeSetupPyInsecurely", options.analyzeSetupPyInsecurely.toString())` (`DependencyAnalyzer.kt:97-103`). When the flag is `false`, a project requiring `setup.py` resolution SHALL be rejected with a path-free typed error `SetupPyResolutionRejected` (a sealed subtype of `ProjectAnalysisException`, `DependencyAnalyzer.kt:30-32`) via the rejection gate at `DependencyAnalyzer.kt:148-164` (early-return at `:152` when the flag is `true`, throws `SetupPyResolutionRejected` at `:162`). Errors are path-free (Invariant #24).

#### Scenario: Reject setup.py in secure mode

- **WHEN** a project requires `setup.py` execution for dependency resolution and `analyzeSetupPyInsecurely` is `false` (default)
- **THEN** the analyzer SHALL reject the project with the path-free `SetupPyResolutionRejected` error and SHALL NOT execute any arbitrary Python code.

#### Scenario: Allow setup.py in insecure mode

- **WHEN** a project requires `setup.py` execution for dependency resolution and `analyzeSetupPyInsecurely` is `true`
- **THEN** the early-return at `DependencyAnalyzer.kt:152` applies and the analyzer proceeds with analysis.

### Requirement: View Service Options Passthrough (New)

The `SourcesViewService.sync` method SHALL accept a `DependencyRequestOptions` parameter (default `DependencyRequestOptions()`) and SHALL pass it through to `DependencyAnalyzer.analyzeDependencies`, so that analysis options (excludes/includes, `analyzeSetupPyInsecurely`, package-manager options) set at the view-service boundary reach the analyzer unchanged (`SourcesViewService.kt:81,97`).

#### Scenario: Sync forwards options

- **WHEN** `sync` is invoked with a non-default `DependencyRequestOptions`
- **THEN** `sync` SHALL forward that exact options object to `dependencyAnalyzer.analyzeDependencies(projectRoot, options = options)`.
