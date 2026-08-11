# Dependency Analysis Spec

## MODIFIED Requirements

### Requirement: Dependency Analysis Options (New)

The `DependencyAnalyzer` SHALL no longer mirror ORT configuration fields on the caller surface. The ORT field-mirror plumbing (`excludes`, `includes`, `packageManagerOptions`, `analyzeSetupPyInsecurely` on `DependencyRequestOptions`) SHALL be removed: the effective ORT configuration SHALL come from the loaded/merged pass-through config owned by the `ort-configuration` capability, not from per-call parameters. The sync/analyze path SHALL accept only `projectRoot`, `scopes`, mode (`fresh`/`redownload`), and the optional sparse override paths `ortConfigFile`/`ortRepoConfigFile` (absolute path strings validated via `validateDeserializedPath`), with precedence `explicitFile > discovered > defaults`. No inner JSON schema SHALL be exposed on any tool `inputSchema` for excludes/includes/packageManagerOptions (they are configured via `.ort.yml` / `config.yml` files on disk).

#### Scenario: Default options invoked
- **WHEN** `analyzeDependencies` or `sync` is invoked without explicit overrides
- **THEN** the pass-through loader runs with defaults: no explicit `ortConfigFile`/`ortRepoConfigFile`, auto-discovery applies, and the effective config is derived from discovered files (or ORT defaults when none exist).

#### Scenario: Options threaded through the pipeline
- **WHEN** a caller provides sparse overrides (`ortConfigFile`/`ortRepoConfigFile`)
- **THEN** those validated path overrides SHALL flow into the pass-through loader and the effective ORT configuration used by `DependencyAnalyzer` via `SourcesViewService.sync`.

#### Scenario: No ORT field-mirror params on sync tools
- **WHEN** `sync_dependencies`, `check_dependencies`, or `read_dependency_sources` is invoked
- **THEN** the tool input accepts only `projectRoot`/`scopes`/`fresh`/`redownload` (plus optional `ortConfigFile`/`ortRepoConfigFile` overrides) and SHALL NOT expose excludes/includes/packageManagerOptions/allowDynamicVersions or any other ORT field mirror.

#### Scenario: Sparse overrides are validated path strings
- **WHEN** `ortConfigFile`/`ortRepoConfigFile` are provided
- **THEN** they SHALL be validated via `validateDeserializedPath` (UNC/length/`..` traversal/absolute/regular-file) and take precedence over discovered files; they SHALL NOT act as a field mirror.

### Requirement: Single Shared Repository/Analyzer Configuration (New)

The `DependencyAnalyzer` SHALL derive the effective configuration ONCE per sync from the pass-through loader (`OrtConfigLoader.loadEffective(projectRoot)`, owned by `ort-configuration`) and SHALL construct `Analyzer(config = effective.mergedAnalyzerConfiguration)` where `mergedAnalyzerConfiguration = ortConfig.analyzer.merge(repoConfig.analyzer)`. The effective `RepositoryConfiguration` (the loaded repo config itself, no manual synthesis) SHALL be passed to BOTH managed-file discovery and analysis, and `findManagedFiles` SHALL be called exactly once per sync (Invariant #29 single-scan). Discovery and both config loads SHALL complete BEFORE any `findManagedFiles` call; no callee may recall `findManagedFiles`. An integration spy SHALL assert `findManagedFiles` is invoked exactly once.

#### Scenario: Patterns passed to ORT scan
- **WHEN** the analyzer runs with a repository config containing exclude/include patterns
- **THEN** the loaded `RepositoryConfiguration` SHALL be derived once per sync and reused for both `findManagedFiles` and `analyze`, so the single-scan invariant (Invariant #29) holds and the same scope decision applies to both.

#### Scenario: Single scan after config load
- **WHEN** a sync runs with a discovered `.ort.yml`
- **THEN** the config is loaded and merged before `findManagedFiles`, `findManagedFiles` runs exactly once, and the same `ManagedFileInfo` (carrying the effective repository configuration) flows into `analyze`.

#### Scenario: Manual config synthesis is removed
- **WHEN** a sync computes its ORT configuration
- **THEN** no empty `AnalyzerConfiguration()` + `withPackageManagerOption` loop and no manual `RepositoryConfiguration(excludes, includes)` synthesis SHALL occur; only the pass-through load + merge path is used.

### Requirement: Secure-by-Default Setup.py Analysis (New)

The system SHALL implement a secure-by-default policy for `setup.py` execution WITHOUT a caller-facing `analyzeSetupPyInsecurely` flag (the field-mirror plumbing is removed). The policy SHALL be governed by the effective pass-through config: when the effective config enables insecure `setup.py` analysis, the system SHALL emit a `PIP_INSECURE_ENABLED` warning (path-free, Invariant #24) rather than silently running `setup.py`. When the effective config does not enable it, a project requiring `setup.py` resolution SHALL be rejected with the path-free typed error `SetupPyResolutionRejected` (a sealed subtype of `ProjectAnalysisException`).

#### Scenario: Reject setup.py in secure mode
- **WHEN** a project requires `setup.py` execution for dependency resolution and the effective config does not enable insecure analysis (secure default)
- **THEN** the analyzer SHALL reject the project with the path-free `SetupPyResolutionRejected` error and SHALL NOT execute any arbitrary Python code.

#### Scenario: Allow setup.py in insecure mode
- **WHEN** the effective config enables insecure `setup.py` analysis
- **THEN** the analyzer proceeds with analysis and the sync SHALL record a `PIP_INSECURE_ENABLED` warning (deduplicated per sync, Invariant #24).

### Requirement: View Service Options Passthrough (New)

The `SourcesViewService.sync` method SHALL thread the pass-through effective configuration (from `OrtConfigLoader.loadEffective(projectRoot)`) to `DependencyAnalyzer.analyzeDependencies` so the same loaded/merged config governs analysis, and SHALL persist configuration provenance in `manifest.json`: `{globalFile, globalMtimeMs, repoFile, repoMtimeMs, envSnapshotHash, warnings}`. Manifest path strings SHALL be guarded by `validateDeserializedPath` and the manifest SHALL respect `MAX_MANIFEST_SIZE` (Invariant #17). The old `DependencyRequestOptions` parameter SHALL be removed from `sync`; no per-call ORT field mirror passes through the view service.

#### Scenario: Sync forwards options
- **WHEN** `sync` is invoked
- **THEN** it SHALL forward the pass-through effective configuration to `dependencyAnalyzer.analyzeDependencies` (rather than a caller-supplied field-mirror options object) and the manifest SHALL persist the configuration provenance block.

#### Scenario: Manifest provenance is guarded
- **WHEN** a manifest with configuration provenance is read back
- **THEN** all path strings SHALL pass `validateDeserializedPath` and the file SHALL be size-guarded (`MAX_MANIFEST_SIZE`) before use.
