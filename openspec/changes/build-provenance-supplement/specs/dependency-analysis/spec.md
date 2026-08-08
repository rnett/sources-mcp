## MODIFIED Requirements

### Requirement: Dependency Analysis Execution (Update)

The `DependencyAnalyzer` SHALL run the OSS Review Toolkit (ORT) Analyzer against a provided project directory and return an `OrtResult` representing the dependency graph. The analyzer's supported package-manager factory selection SHALL contain every factory in `PackageManagerFactory.ALL` except the one whose descriptor id is `Unmanaged`, and MUST NOT hardcode a narrower set. The analyzer SHALL translate the `includeBuildProvenance` flag from the caller's `DependencyRequestOptions` into supplementary build-time analysis: when `includeBuildProvenance` is `true`, the analyzer SHALL invoke the build-provenance supplementary services to capture direct-artifact build-time dependencies (Gradle plugins/build-script classpath and Maven build extensions) and merge them into the analyzed result, without adding any `findManagedFiles()` call (Single-Scan Invariant #29). Because `org.ossreviewtoolkit.model.config.AnalyzerConfiguration` is ORT-owned and cannot carry project-specific flags, the ownership of `includeBuildProvenance` SHALL rest in `DependencyRequestOptions.includeBuildProvenance: Boolean` (default `false`); the `DependencyAnalyzer` SHALL translate it into ORT invocation via `withPackageManagerOption` or internal branching, never by adding a field to the ORT model.

#### Scenario: Analyze Supported Project

- **WHEN** a valid project directory (e.g., Gradle, NPM) is analyzed
- **THEN** the analyzer returns an `OrtResult` containing the project metadata and dependency graph

#### Scenario: Analyze Unsupported or Empty Directory

- **WHEN** an empty directory or a directory without supported package manager manifests is analyzed
- **THEN** the analyzer throws an `IllegalArgumentException` with the exact path-free message `projectRoot contains no supported projects`; the full project root SHALL appear only in server-side log output

#### Scenario: Supported factory selection excludes only Unmanaged

- **WHEN** the analyzer's supported package-manager factory selection is inspected
- **THEN** it is set-equal to `PackageManagerFactory.ALL` minus the `Unmanaged` factory and contains key ecosystem factories (e.g., Gradle, NPM, Maven, Cargo, Go, Pip)

#### Scenario: Directory with only non-manifest files is rejected

- **WHEN** a directory containing only non-manifest files (e.g., a `README.txt`) is analyzed
- **THEN** `ProjectAnalysisException.NoSupportedProjects` is thrown with the exact path-free message `projectRoot contains no supported projects`, and the `Unmanaged` manager does not cause the directory to be reported as a project

#### Scenario: Same directory gains a manifest (positive control)

- **WHEN** the same directory gains a `build.gradle`
- **THEN** a Gradle project is detected

#### Scenario: Build provenance enabled yields supplementary artifacts

- **WHEN** `analyzeDependencies` is invoked with `includeBuildProvenance = true` on a project that declares Gradle plugins, a `buildscript.classpath`, or Maven build extensions
- **THEN** the supplementary services are invoked and the resulting analyzed result includes the direct-artifact build-time dependencies, each tagged in the view manifest with `isSupplementary = true`

#### Scenario: Build provenance disabled by default excludes supplements

- **WHEN** `analyzeDependencies` is invoked without `includeBuildProvenance` (default `false`)
- **THEN** no supplementary services run and no synthetic `build:` scopes or supplementary dependencies appear in the result

#### Scenario: Build provenance does not add a second scan

- **WHEN** `analyzeDependencies` runs with `includeBuildProvenance = true`
- **THEN** supplementary build-time discovery reuses the existing managed-file scan and never calls ORT `findManagedFiles()` a second time (Single-Scan Invariant #29)

### Requirement: Path-Free Error Surface for sync_dependencies (Update)

The `sync_dependencies` tool SHALL validate `projectRoot` with the exact ordered contract shared with `read_dependency_sources` and `check_dependencies`:

0. a missing arguments object SHALL return the `NO_ARGUMENTS` error, and an absent or blank `projectRoot` SHALL return the `PROJECT_ROOT_BLANK` error; both are checked before validation and without raising an exception
1. `projectRoot exceeds 4096 characters` → error
2. `projectRoot must be an absolute path` → error
3. `projectRoot must be a local path (UNC paths are not supported)` → error

Validation is path-free (no filesystem access before validation); relative roots SHALL be rejected rather than resolved against the server working directory. Validation failures, blank/missing `projectRoot`, and analyzer precondition failures SHALL be returned to the client with `isError=true` following the Structured Error Response Contract: exactly one `TextContent` rendered `Error: <message>\nHint: <hint>` plus `structuredContent` carrying `status: "error"`, a compile-time `errorCode` mapped by exception type through the shared exhaustive typed-failure mapping, the bare `message`, and the `hint` — e.g., `Error: projectRoot exceeds 4096 characters`, `Error: projectRoot must be an absolute path`, `Error: projectRoot must be a local path (UNC paths are not supported)`, `Error: 'projectRoot' is required and must not be blank.`, `Error: projectRoot does not exist`, `Error: projectRoot is not a directory`, `Error: projectRoot contains no supported projects`. Error codes SHALL map: missing arguments object → `NO_ARGUMENTS`; absent or blank `projectRoot` → `PROJECT_ROOT_BLANK`; length → `PROJECT_ROOT_TOO_LONG`; relative → `PROJECT_ROOT_NOT_ABSOLUTE`; UNC → `PROJECT_ROOT_UNC_UNSUPPORTED`; non-existent root → `PROJECT_ROOT_NOT_FOUND`; non-directory root → `PROJECT_ROOT_NOT_DIRECTORY`; no supported projects → `PROJECT_ROOT_NO_SUPPORTED_PROJECTS`; barrier busy → `SERVER_BUSY`; analysis-execution failure → `ANALYSIS_FAILED` (ORT-generated text stays server-side); every other execution failure → `INTERNAL_ERROR` with the tool's existing fixed fallback message (`Internal error while syncing dependencies. Check server logs for details.`) and SHALL be logged server-side with full path context. `CancellationException` SHALL be rethrown before any error mapping (Invariant #25). No client-visible error message SHALL contain an absolute filesystem path. The error contract SHALL extend to the supplementary build-provenance services: any exception raised by a supplementary service (Gradle plugin or Maven build-extension parsing) SHALL be sanitized to a path-free message before it reaches the MCP client (Invariant #24), full paths appearing only in server-side logs. When synchronization succeeds but some dependencies failed to materialize, the result SHALL keep `isError=false` and follow the Partial Sync Failure Reporting contract (a `failedDependencies:` block appended to the success output plus success `structuredContent`).

#### Scenario: Ordered root validation rejects unsafe input

- **WHEN** `sync_dependencies` is called with a 4097-character root, a relative root, or a UNC root
- **THEN** the server returns `isError=true` with the corresponding rendered text (`Error: projectRoot exceeds 4096 characters` / `Error: projectRoot must be an absolute path` / `Error: projectRoot must be a local path (UNC paths are not supported)`), each with a `Hint:` line and the matching `errorCode` in `structuredContent`, without disclosing the rejected path

#### Scenario: Missing or blank projectRoot is rejected before validation

- **WHEN** `sync_dependencies` is called with no arguments object, or with an arguments object whose `projectRoot` is absent or blank
- **THEN** the server returns `isError=true` with `Error: No arguments provided.` (errorCode `NO_ARGUMENTS`) or `Error: 'projectRoot' is required and must not be blank.` (errorCode `PROJECT_ROOT_BLANK`) respectively, each with its registry `Hint:` line, without raising an exception

#### Scenario: Analyzer precondition failures remain actionable and path-free

- **WHEN** `sync_dependencies` is called with a non-existent root, a path that is a file, or a directory without supported package manager manifests
- **THEN** the server returns `isError=true` with respectively `Error: projectRoot does not exist`, `Error: projectRoot is not a directory`, or `Error: projectRoot contains no supported projects`, each with a `Hint:` line and the matching `errorCode`, and the response contains no absolute filesystem path

#### Scenario: Analysis failure is typed and path-free

- **WHEN** ORT dependency analysis fails to complete
- **THEN** the server returns `isError=true` with `Error: Dependency analysis failed.` plus its registry `Hint:` line and `errorCode` `ANALYSIS_FAILED`, and the ORT-generated analysis text appears only in server-side logs

#### Scenario: Service failure is sanitized

- **WHEN** synchronization fails with an exception whose message contains an absolute filesystem path
- **THEN** the server returns `isError=true` with the fixed generic message rendered as `Error: Internal error while syncing dependencies. Check server logs for details.` plus a `Hint:` line and `errorCode` `INTERNAL_ERROR`, the response contains no absolute path, and the full failure is logged server-side only

#### Scenario: Server busy is distinguishable

- **WHEN** synchronization cannot proceed because another operation holds the CAS barrier
- **THEN** the server returns `isError=true` with the message `Server is busy preparing dependency sources for another operation; retry shortly.`, a retry hint, and `errorCode` `SERVER_BUSY`

#### Scenario: Supplementary service failure is sanitized and path-free

- **WHEN** a supplementary build-provenance service (Gradle plugin or Maven build-extension discovery) fails with an exception whose message references an absolute filesystem path (e.g., a malformed `.mvn/extensions.xml` or an unreadable settings file)
- **THEN** the server returns `isError=true` with a path-free message and `errorCode` `INTERNAL_ERROR`, the response contains no absolute path, and the full path-qualified failure is logged server-side only (Invariant #24)

#### Scenario: Cancellation propagates

- **WHEN** the coroutine running `sync_dependencies` is cancelled during synchronization
- **THEN** the `CancellationException` propagates to the caller rather than being converted into an error result

#### Scenario: Cancellation during a supplementary service propagates

- **WHEN** the coroutine running a supplementary build-provenance service is cancelled
- **THEN** the catch block re-throws the `CancellationException` before handling any other exception, and no `isError` result or partial state is committed from that service (Invariant #25)

## ADDED Requirements

### Requirement: Synthetic Build Scopes (New)

The system SHALL reserve two internal synthetic scopes for build provenance, `build:gradlePlugins` and `build:mavenExtensions`, prefixed with `build:`. These scopes SHALL be isolated from user-defined scopes, excluded from exact-identity view-selection equivalence in the same way other non-user scopes are, and only present in a view when `includeBuildProvenance` is enabled. Scope matching for these synthetic scopes SHALL be exact (case-sensitive on the full scope name); user scope filtering (`depScope == userScope || depScope.endsWith(":$userScope")`) SHALL NOT rewrite or intercept synthetic `build:` scopes, which are yielded only when build provenance is active. In an ORT PR (Phase 2), upstream may expose these as `buildscript:`-prefixed scopes; the server SHALL retain the `build:` prefix as the canonical internal naming and document the `buildscript:` variant as an upstream alias/mapping rather than changing the internal contract.

#### Scenario: Synthetic scopes are reserved and isolated

- **WHEN** `includeBuildProvenance` is enabled and the analyzer discovers supplementary artifacts
- **THEN** supplementary Gradle dependencies map to `build:gradlePlugins` and supplementary Maven dependencies map to `build:mavenExtensions`, both are tagged `isSupplementary = true`, and they do not appear in a view synced without build provenance

#### Scenario: Synthetic scopes are transparently documented

- **WHEN** the scope universe is inspected after a build-provenance sync
- **THEN** `build:gradlePlugins` and `build:mavenExtensions` match exactly (no prefix rewrite, no case-insensitive matching), and this deviation from user scope suffix-matching is documented as transparent per Invariant #32 (mirroring the existing "Suffix scope matching is transparent" note at `openspec/specs/dependency-analysis/spec.md`)

#### Scenario: ORT buildscript prefix is an upstream alias

- **WHEN** an ORT PR (Phase 2) emits a `buildscript:`-prefixed scope for build-script dependencies
- **THEN** the server SHALL document the mapping between the internal `build:` prefix and the upstream `buildscript:` prefix; the internal synthetic `build:` scopes remain canonical and the upstream `buildscript:` naming is treated as an alias for compatibility

### Requirement: Supplementary Manifest Tagging (New)

The `ViewManifest` SHALL include an `isSupplementary` boolean on build-provenance entries: a `ViewDependency` SHALL carry `isSupplementary: Boolean` (default `false`), and the `ViewManifest` SHALL record whether the view includes supplementary dependencies (e.g., an `isSupplementary`/`hasSupplementary` flag). Manifest deserialization SHALL validate all new boolean fields with the same strictness as existing schema fields, and any string sourced from `python-inspector` or a supplementary service SHALL pass the same safety validation applied to `projectRoot` (UNC rejection, length bounds) before being used in `Path.of`, `Files.list`, or `resolve` (Invariant #17). In-memory maps of parsed plugin/build-script coordinates SHALL be bounded (Invariant #30).

#### Scenario: Supplementary dependencies are distinguishable

- **WHEN** a view manifest records a build-provenance dependency
- **THEN** the corresponding `ViewDependency.isSupplementary` is `true`, primary dependencies remain `isSupplementary = false`, and the manifest records that supplementary entries are present

#### Scenario: Supplementary strings are validated before filesystem use

- **WHEN** a supplementary service or `python-inspector` returns strings used to construct `Path.of`/`resolve` paths
- **THEN** those strings SHALL pass UNC rejection and length-limit checks before any filesystem operation, matching the `projectRoot` validation contract (Invariant #17)

#### Scenario: Parsed coordinate maps are bounded

- **WHEN** a supplementary service accumulates parsed Gradle plugin or Maven build-extension coordinates
- **THEN** the in-memory accumulation is bounded by a configurable maximum size or TTL, preventing unbounded growth in a long-running server process (Invariant #30)
