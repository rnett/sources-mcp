## MODIFIED Requirements

### Requirement: Dependency Analysis Execution (Update)

The `DependencyAnalyzer` SHALL execute ORT analysis using the caller-provided `AnalyzerConfiguration` and a single shared `RepositoryConfiguration` throughout the entire pipeline. It MUST NOT instantiate default `AnalyzerConfiguration` or `RepositoryConfiguration` objects internally when performing managed-file discovery (`findManagedFiles`) or analysis (`analyze`). The `RepositoryConfiguration` SHALL be derived once from the supplied `AnalyzerConfiguration`'s excludes/includes and SHALL be the same instance passed to both `findManagedFiles` and `analyze`, so that discovery and resolution apply identical include/exclude and path rules (Invariant #29). The flow of excludes/includes is `DependencyRequestOptions.excludes/includes -> AnalyzerConfiguration -> RepositoryConfiguration` (Invariant #27 spec-signature parity). Before `findManagedFiles`/`analyze` runs, the five helper binaries (python-inspector, nuget-inspector, mix_sbom, bombom, buildozer) SHALL be provisioned via `ToolProvisioner` and their directories SHALL be prepended to the per-analysis-call `PATH` environment map (see `tools/spec.md`).

#### Scenario: Patterns passed to ORT scan
- **WHEN** the analyzer is invoked with specific `Include` or `Exclude` patterns
- **THEN** these patterns SHALL be passed to the underlying ORT `findManagedFiles` call and reused for `analyze` via the same `RepositoryConfiguration`, ensuring a single-scan for the project root.

#### Scenario: findManagedFiles invoked exactly once per sync (cached path)
- **WHEN** `check_dependencies` (which computes the dependency hash via `resolveManagedFilesCached` / `BoundedLruCache`) runs immediately before `sync` for the same project root
- **THEN** the managed-file resolution is served from the process-local bounded LRU cache and `sync` performs exactly one `findManagedFiles` call per synchronization request.

#### Scenario: findManagedFiles invoked exactly once per sync (uncached direct path)
- **WHEN** `sync` invokes `analyzeDependencies` directly and the project root is not present in the managed-files cache
- **THEN** exactly one `findManagedFiles` call SHALL occur for that synchronization request, and the discovered `RepositoryConfiguration` SHALL be shared with the subsequent `analyze` call.

#### Scenario: Helper binaries provisioned before analysis
- **WHEN** ORT analysis runs for a helper-backed package manager (Pip, NuGet, Mix, Rebar3, Bazel)
- **THEN** the corresponding helper binary SHALL be available on the per-analysis-call `PATH` (via CAS hit, existing `PATH` entry, or first-use download), and ORT SHALL perform version checking, lookup, and execution without custom invocation logic.

## ADDED Requirements

### Requirement: Secure-by-Default Setup.py Analysis (New)

The system SHALL implement a secure-by-default policy for `setup.py` execution. The `analyzeSetupPyInsecurely` flag SHALL be defined on `DependencyRequestOptions` with a default value of `false`, and SHALL be mapped by `DependencyAnalyzer` to the ORT PIP package-manager option via `withPackageManagerOption("PIP", "analyzeSetupPyInsecurely", ...)`. This single canonical definition replaces any inconsistent placement.

#### Scenario: Reject setup.py in secure mode
- **WHEN** a project requires `setup.py` execution for dependency resolution and `analyzeSetupPyInsecurely` is `false` (default)
- **THEN** the analyzer SHALL reject the project with a path-free typed error (mapped to the `ANALYSIS_FAILED` MCP error code) and SHALL NOT execute any arbitrary Python code.

#### Scenario: Allow setup.py in insecure mode
- **WHEN** a project requires `setup.py` execution for dependency resolution and `analyzeSetupPyInsecurely` is `true`
- **THEN** the analyzer SHALL proceed with analysis using the provisioned `python-inspector`.

### Requirement: Dev-Scope Pattern Mapping (New)

The system SHALL maintain a documented pattern table of named "development" scopes per ecosystem (NPM: `devDependencies`; Gradle: `testImplementation`/`testRuntimeOnly`/`testCompile` and variants, `developmentOnly`, `testFixtures*`; Maven: `test` and by convention `provided`/`system`) used for consistent dev-scope filtering, and SHALL NOT claim a named Pip dev scope — Pip dev handling is via `python-inspector` markers/extras only.

#### Scenario: Named-scope ecosystems filter consistently
- **WHEN** a "dev-scope" is requested for NPM, Gradle, or Maven
- **THEN** only the development dependencies matching the pattern table SHALL be materialized, and requesting "production" SHALL exclude them.

#### Scenario: Pip has no named dev scope
- **WHEN** Pip fixtures are used to verify dev handling
- **THEN** they SHALL exercise explicit extras/markers via the provisioned `python-inspector`, and Pip SHALL NOT be claimed in the named dev-scope isolation table.
