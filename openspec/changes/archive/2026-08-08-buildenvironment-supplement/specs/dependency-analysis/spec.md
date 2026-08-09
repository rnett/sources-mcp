## MODIFIED Requirements

### Requirement: Dependency Analysis Execution (Update)

The `DependencyAnalyzer` SHALL run the OSS Review Toolkit (ORT) Analyzer against a provided project directory and return an `OrtResult` representing the dependency graph. The analyzer's supported package-manager factory selection SHALL contain every factory in `PackageManagerFactory.ALL` except the one whose descriptor id is `Unmanaged`, and MUST NOT hardcode a narrower set. The system SHALL ALWAYS invoke Gradle build-dependency discovery (`GradlePluginSupplementService.resolve`) as an unconditional step in `SourcesViewService.sync` when ORT `findManagedFiles` reports one or more Gradle-managed files for the project root: the discovery SHALL execute `gradle buildEnvironment --console=plain --quiet` online by default (env `SOURCES_MCP_BUILD_ENV_OFFLINE=true` appends `--offline`), parse the resolved buildscript classpath including transitive dependencies, and merge the results into `filteredPackages` tagged via `supplementaryIds`; no opt-in flag SHALL be required. `DependencyRequestOptions.includeBuildProvenance` is removed: there is no `includeBuildProvenance` field on `DependencyRequestOptions` and no `if (options.includeBuildProvenance)` guard in the sync path. Because `org.ossreviewtoolkit.model.config.AnalyzerConfiguration` is ORT-owned and cannot carry project-specific flags, build-dependency discovery runs outside the ORT analyzer invocation, never by adding a field to the ORT model, and without adding any `findManagedFiles()` call (Single-Scan Invariant #29).

The discovery SHALL resolve the Gradle executable preferring `projectRoot/gradlew[.bat]` when present (`file.isFile`), else `gradle` on PATH. Each root SHALL be bounded by a per-root timeout configured via `SOURCES_MCP_BUILD_ENV_TIMEOUT_MS` (default 90000 ms) enforced with timed `waitFor(timeout, MILLISECONDS)` + `destroyForcibly()` in `withContext(Dispatchers.IO)`, with `CancellationException` rethrown, and subprocess output SHALL be capped (2 MiB / 20k lines / 500 coordinates per root). Discovery failures (non-zero exit, timeout, missing wrapper, network or daemon failure) are best-effort and non-fatal: they degrade to an empty supplementary list with a sanitized, path-free warning and SHALL NOT fail `sync`, per the non-fatal contract of the `Path-Free Error Surface for sync_dependencies` requirement.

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

#### Scenario: Build dependencies always present

- **WHEN** `sync` completes successfully on a project with Gradle-managed files
- **THEN** the resulting view SHALL contain a `build:gradlePlugins` scope holding at minimum the direct buildscript classpath and its transitive closure as reported by `buildEnvironment` on that project's wrapper version, with real versions and without fabricated `1.0.0` versions

#### Scenario: Build dependencies are online by default

- **WHEN** `sync` runs Gradle build-dependency discovery without configuration
- **THEN** the discovery SHALL run `buildEnvironment` online (no `--offline`), so a cold-cache `sync` yields the full transitive closure rather than a truncated offline graph, unless `SOURCES_MCP_BUILD_ENV_OFFLINE=true`

#### Scenario: Build dependency discovery does not add a second scan

- **WHEN** `sync` runs Gradle build-dependency discovery
- **THEN** the discovery reuses the existing managed-file scan (passing the `managedFiles` already collected) and never calls ORT `findManagedFiles()` a second time (Single-Scan Invariant #29)

#### Scenario: Build dependency discovery failure is non-fatal

- **WHEN** Gradle build-dependency discovery fails (non-zero exit, timeout, missing wrapper, or network/daemon failure)
- **THEN** `sync` still succeeds with `isError=false`, `build:gradlePlugins` absent, and a sanitized, path-free warning surfaced in `structuredContent.warning` and the human text above the view output (Invariant #24); `CancellationException` is rethrown rather than converted into a failure result (Invariant #25)

### Requirement: Path-Free Error Surface for sync_dependencies (Update)

The `sync_dependencies` tool SHALL validate `projectRoot` with the exact ordered contract shared with `read_dependency_sources` and `check_dependencies`:

0. a missing arguments object SHALL return the `NO_ARGUMENTS` error, and an absent or blank `projectRoot` SHALL return the `PROJECT_ROOT_BLANK` error; both are checked before validation and without raising an exception
1. `projectRoot exceeds 4096 characters` → error
2. `projectRoot must be an absolute path` → error
3. `projectRoot must be a local path (UNC paths are not supported)` → error

Validation is path-free (no filesystem access before validation); relative roots SHALL be rejected rather than resolved against the server working directory. Validation failures, blank/missing `projectRoot`, and analyzer precondition failures SHALL be returned to the client with `isError=true` following the Structured Error Response Contract: exactly one `TextContent` rendered `Error: <message>\nHint: <hint>` plus `structuredContent` carrying `status: "error"`, a compile-time `errorCode` mapped by exception type through the shared exhaustive typed-failure mapping, the bare `message`, and the `hint` — e.g., `Error: projectRoot exceeds 4096 characters`, `Error: projectRoot must be an absolute path`, `Error: projectRoot must be a local path (UNC paths are not supported)`, `Error: 'projectRoot' is required and must not be blank.`, `Error: projectRoot does not exist`, `Error: projectRoot is not a directory`, `Error: projectRoot contains no supported projects`. Error codes SHALL map: missing arguments object → `NO_ARGUMENTS`; absent or blank `projectRoot` → `PROJECT_ROOT_BLANK`; length → `PROJECT_ROOT_TOO_LONG`; relative → `PROJECT_ROOT_NOT_ABSOLUTE`; UNC → `PROJECT_ROOT_UNC_UNSUPPORTED`; non-existent root → `PROJECT_ROOT_NOT_FOUND`; non-directory root → `PROJECT_ROOT_NOT_DIRECTORY`; no supported projects → `PROJECT_ROOT_NO_SUPPORTED_PROJECTS`; barrier busy → `SERVER_BUSY`; analysis-execution failure → `ANALYSIS_FAILED` (ORT-generated text stays server-side); every other execution failure → `INTERNAL_ERROR` with the tool's existing fixed fallback message (`Internal error while syncing dependencies. Check server logs for details.`) and SHALL be logged server-side with full path context. `CancellationException` SHALL be rethrown before any error mapping (Invariant #25). No client-visible error message SHALL contain an absolute filesystem path. When synchronization succeeds but some dependencies failed to materialize, the result SHALL keep `isError=false` and follow the Partial Sync Failure Reporting contract (a `failedDependencies:` block appended to the success output plus success `structuredContent`).

`isError=true` and `INTERNAL_ERROR` apply ONLY to fatal view-creation failures: manifest write, CAS/indexing, or an Analyzer crash. Best-effort supplementary `buildEnvironment` discovery is non-fatal and SHALL NOT set `isError=true` and SHALL NOT produce `INTERNAL_ERROR`: when supplementary `buildEnvironment` discovery fails (non-zero exit, timeout, missing wrapper, network or daemon failure, or parse failure), the system SHALL return `isError=false`, produce the view with the full ORT analysis preserved and the manifest written, and emit a sanitized warning in BOTH `structuredContent.warning` (machine-readable) and human text stitched above the view output, rendered `Warning: Gradle build dependencies unavailable (<reason>): <sanitized>` where `<reason>` is `NO_GRADLE`, `TIMEOUT`, `NETWORK`, or `PARSE` and `<sanitized>` contains no absolute filesystem path (absolute paths appear only in server-side logs, Invariant #24). Supplementary failures SHALL NOT populate the `failedDependencies:` block (that block is reserved for materialization failures per the `Partial Sync Failure Reporting` requirement).

#### Scenario: Ordered root validation rejects unsafe input

- **WHEN** `sync_dependencies` is called with a 4097-character root, a relative root, or a UNC root
- **THEN** the server returns `isError=true` with the corresponding rendered text (`Error: projectRoot exceeds 4096 characters` / `Error: projectRoot must be an absolute path` / `Error: projectRoot must be a local path (UNC paths are not supported)`), each with a `Hint:` line and the matching `errorCode` (`PROJECT_ROOT_TOO_LONG` / `PROJECT_ROOT_NOT_ABSOLUTE` / `PROJECT_ROOT_UNC_UNSUPPORTED`) in `structuredContent`, without disclosing the rejected path and without invoking synchronization

#### Scenario: Missing or blank projectRoot is rejected before validation

- **WHEN** `sync_dependencies` is called with no arguments object, or with an arguments object whose `projectRoot` is absent or blank
- **THEN** the server returns `isError=true` with `Error: No arguments provided.` (errorCode `NO_ARGUMENTS`) or `Error: 'projectRoot' is required and must not be blank.` (errorCode `PROJECT_ROOT_BLANK`) respectively, each with its registry `Hint:` line, without raising an exception and without invoking synchronization

#### Scenario: Analyzer precondition failures remain actionable and path-free

- **WHEN** `sync_dependencies` is called with a non-existent root, a path that is a file, or a directory without supported package manager manifests
- **THEN** the server returns `isError=true` with respectively `Error: projectRoot does not exist`, `Error: projectRoot is not a directory`, or `Error: projectRoot contains no supported projects`, each with a `Hint:` line and the matching `errorCode` (`PROJECT_ROOT_NOT_FOUND` / `PROJECT_ROOT_NOT_DIRECTORY` / `PROJECT_ROOT_NO_SUPPORTED_PROJECTS`), and the response contains no absolute filesystem path

#### Scenario: Server busy is distinguishable

- **WHEN** synchronization cannot proceed because another operation holds the CAS barrier
- **THEN** the server returns `isError=true` with the message `Server is busy preparing dependency sources for another operation; retry shortly.`, a retry hint, and `errorCode` `SERVER_BUSY`

#### Scenario: Analysis failure is typed and path-free

- **WHEN** ORT dependency analysis fails to complete
- **THEN** the server returns `isError=true` with `Error: Dependency analysis failed.` plus its registry `Hint:` line and `errorCode` `ANALYSIS_FAILED`, and the ORT-generated analysis text appears only in server-side logs

#### Scenario: Service failure is sanitized

- **WHEN** synchronization fails with an exception whose message contains an absolute filesystem path
- **THEN** the server returns `isError=true` with the fixed generic message rendered as `Error: Internal error while syncing dependencies. Check server logs for details.` plus a `Hint:` line and `errorCode` `INTERNAL_ERROR`, the response contains no absolute path, and the full failure is logged server-side only

#### Scenario: Cancellation propagates

- **WHEN** the coroutine running `sync_dependencies` is cancelled during synchronization
- **THEN** the `CancellationException` propagates to the caller rather than being converted into an error result

#### Scenario: Supplementary service failure is sanitized and path-free

- **WHEN** a supplementary build-provenance service (Gradle plugin or Maven build-extension discovery) fails with an exception whose message references an absolute filesystem path (e.g., a malformed `.mvn/extensions.xml` or an unreadable settings file)
- **THEN** the server returns `isError=false` with the sync result (view produced), `build:gradlePlugins` absent, a sanitized path-free warning in `structuredContent.warning` and the human text (`Warning: Gradle build dependencies unavailable (<reason>): <sanitized>`), no `failedDependencies:` block, and no `INTERNAL_ERROR`; the full path-qualified failure is logged server-side only (Invariant #24)

#### Scenario: Supplementary discovery failure degrades with a warning

- **WHEN** best-effort supplementary `buildEnvironment` discovery fails (e.g., timeout or network error) during an otherwise successful sync
- **THEN** the server returns `isError=false` with the view produced, `build:gradlePlugins` absent, no `failedDependencies:` block, and a top-level warning rendered `Warning: Gradle build dependencies unavailable (<reason>): <sanitized>` in both `structuredContent.warning` and the human text above the view output, containing no absolute filesystem path

#### Scenario: Cancellation during a supplementary service propagates

- **WHEN** the coroutine running a supplementary build-provenance service is cancelled
- **THEN** the catch block re-throws the `CancellationException` before handling any other exception, and no `isError` result or partial state is committed from that service (Invariant #25)

### Requirement: Synthetic Build Scopes (Update)

The system SHALL reserve two internal synthetic scopes for build provenance, `build:gradlePlugins` and `build:mavenExtensions`, prefixed with `build:`. These scopes SHALL be isolated from user-defined scopes and excluded from exact-identity view-selection equivalence in the same way other non-user scopes are. Synthetic scopes `build:gradlePlugins` (and `build:mavenExtensions` where applicable) contain the full resolved buildscript classpath (direct + transitive) as discovered via `buildEnvironment` (online); `build:gradlePlugins` is present in a view whenever ORT detects Gradle-managed files and discovery yields at least one coordinate; it is absent when no Gradle project is detected, when discovery yields zero coordinates, or when discovery fails (see the `Path-Free Error Surface for sync_dependencies` requirement). Scope matching for these synthetic scopes SHALL be exact (case-sensitive on the full scope name); user scope filtering (`depScope == userScope || depScope.endsWith(":$userScope")`) SHALL NOT rewrite or intercept synthetic `build:` scopes. In an ORT PR (Phase 2), upstream may expose these as `buildscript:`-prefixed scopes; the server SHALL retain the `build:` prefix as the canonical internal naming and document the `buildscript:` variant as an upstream alias/mapping rather than changing the internal contract.

#### Scenario: Synthetic scopes are reserved and isolated

- **WHEN** a sync on a project with Gradle-managed files completes and discovery yields supplementary build artifacts
- **THEN** supplementary Gradle dependencies map to `build:gradlePlugins` and supplementary Maven dependencies map to `build:mavenExtensions`, both are tagged `isSupplementary = true`, and they are isolated from user-defined scopes

#### Scenario: Synthetic scopes are transparently documented

- **WHEN** the scope universe is inspected after a build-provenance sync
- **THEN** `build:gradlePlugins` and `build:mavenExtensions` match exactly (no prefix rewrite, no case-insensitive matching), and this deviation from user scope suffix-matching is documented as transparent per Invariant #32 (mirroring the existing "Suffix scope matching is transparent" note at `openspec/specs/dependency-analysis/spec.md`)

#### Scenario: ORT buildscript prefix is an upstream alias

- **WHEN** an ORT PR (Phase 2) emits a `buildscript:`-prefixed scope for build-script dependencies
- **THEN** the server SHALL document the mapping between the internal `build:` prefix and the upstream `buildscript:` prefix; the internal synthetic `build:` scopes remain canonical and the upstream `buildscript:` naming is treated as an alias for compatibility

#### Scenario: Gradle non-plugin project has no build scope

- **WHEN** an ORT-detected Gradle project with an empty buildscript classpath is synced and `sync` succeeds
- **THEN** `build:gradlePlugins` SHALL be absent (no empty scope is synthesized) and `isError=false`

#### Scenario: Non-Gradle project has no build scope

- **WHEN** a project with zero Gradle-managed files (as detected by ORT `findManagedFiles`) is synced and `sync` succeeds
- **THEN** no subprocess is launched, `build:gradlePlugins` is absent, and no warning is emitted

### Requirement: Supplementary Manifest Tagging (Update)

The `ViewManifest` SHALL include an `isSupplementary` boolean on build-provenance entries: a `ViewDependency` SHALL carry `isSupplementary: Boolean` (default `false`), and the `ViewManifest` SHALL record whether the view includes supplementary dependencies (e.g., an `isSupplementary`/`hasSupplementary` flag). Packages synthesized from `buildEnvironment` are tagged `isSupplementary = true` via `supplementaryIds`/`ViewDependency.isSupplementary` regardless of gating (always-on discovery); their `Identifier.type` is `Maven` with `purl` `pkg:maven/<group>/<name>@<version>`, `binaryArtifact = sourceArtifact = vcs = EMPTY`, and description `Gradle buildscript classpath (supplementary, buildEnvironment)`. Manifest deserialization SHALL validate all new boolean fields with the same strictness as existing schema fields, and any string sourced from `python-inspector` or a supplementary service SHALL pass the same safety validation applied to `projectRoot` (UNC rejection, length bounds) before being used in `Path.of`, `Files.list`, or `resolve` (Invariant #17). In-memory maps of parsed plugin/build-script coordinates SHALL be bounded (Invariant #30).

#### Scenario: Supplementary dependencies are distinguishable

- **WHEN** a view manifest records a build-environment-derived dependency
- **THEN** the corresponding `ViewDependency.isSupplementary` is `true`, primary dependencies remain `isSupplementary = false`, and the manifest records that supplementary entries are present

#### Scenario: Supplementary strings are validated before filesystem use

- **WHEN** a supplementary service or `python-inspector` returns strings used to construct `Path.of`/`resolve` paths
- **THEN** those strings SHALL pass UNC rejection and length-limit checks before any filesystem operation, matching the `projectRoot` validation contract (Invariant #17)

#### Scenario: Parsed coordinate maps are bounded

- **WHEN** a supplementary service accumulates parsed Gradle plugin or Maven build-extension coordinates
- **THEN** the in-memory accumulation is bounded by a configurable maximum size or TTL, preventing unbounded growth in a long-running server process (Invariant #30)

#### Scenario: Synthesized build dependencies carry Maven identity

- **WHEN** a package is synthesized from a parsed `buildEnvironment` coordinate
- **THEN** its `Identifier.type` is `Maven` with `purl` `pkg:maven/<group>/<name>@<version>`, `binaryArtifact = sourceArtifact = vcs = EMPTY`, its description is `Gradle buildscript classpath (supplementary, buildEnvironment)`, and no fabricated `1.0.0` version is used

### Requirement: Partial Sync Failure Reporting (Update)

A sync or read that completes with one or more dependencies that could not be materialized SHALL NOT be reported as a tool error: the result SHALL keep `isError=false` because execution succeeded, with result quality conveyed through the failed-dependencies reporting. The success output SHALL append a `failedDependencies:` block with one `- <id> — <reason phrase>` entry per failed dependency (e.g., `- Maven:group:name:1.0 — no source available`), rendered in the tool layer via the shared reason-phrase mapping, and `structuredContent` SHALL be `{"status":"success","failedDependencies":[{"id":"<id>","reason":"<REASON>"}]}`. `ViewManifest.failedDependencies` SHALL be a list of `FailedDependency(id, reason)` records where `reason` is the enum `NO_SOURCE_AVAILABLE`, `DOWNLOAD_FAILED`, or `INTERNAL`; manifests written in the previous format (plain coordinate strings) SHALL be unreadable, an accepted break for the bootstrapping project.

`FailedDependency` entries SHALL be recorded only by the per-dependency catches of the two per-dependency stages: the download stage and the materialize/link stage. All other stages remain terminal failures of the whole sync: analysis preconditions and ORT analysis issues, identifier pre-flight validation, view directory setup, CAS barrier acquisition (reported as the `SERVER_BUSY` tool error), per-dependency CAS lock timeouts (rethrown and aborting the sync), manifest writing, and cache updates. A materialize/link failure SHALL record reason `INTERNAL` and SHALL remove the failed dependency's partially created link state on a best-effort basis.

The `failedDependencies:` block remains reserved for materialization failures (the download and materialize/link stages) only. Build-dependency discovery degradation is NOT a failed dependency: best-effort supplementary `buildEnvironment` failure is reported via `structuredContent.warning` and the human-text warning per the `Path-Free Error Surface for sync_dependencies` requirement, and SHALL NOT append to `failedDependencies:`.

Reason classification is closed. At the ORT interop boundary, an ORT `DownloadException` SHALL be classified by collecting the messages of its suppressed exceptions transitively (excluding its own top-level message): if the collected set is non-empty and every message starts with `No VCS URL provided for ` or `No source artifact URL provided`, the failure SHALL be raised as the typed no-source exception and recorded as `NO_SOURCE_AVAILABLE`; every other `DownloadException` SHALL be raised as the typed download-failed exception and recorded as `DOWNLOAD_FAILED`. This bounded prefix check at the ORT boundary is the only sanctioned inspection of dynamic failure text; every mapping above the boundary is by exception type. Non-download failures caught in a per-dependency catch SHALL record `INTERNAL`. Metadata-only packages SHALL remain silent successes: ORT reports no failure, an empty source directory is materialized, the dependency is listed among synced dependencies, and it SHALL NOT appear in `failedDependencies`.

#### Scenario: Partially failed sync is a success result

- **WHEN** synchronization completes with some dependencies failed to materialize
- **THEN** the result is `isError=false` with the `failedDependencies:` block appended and `structuredContent` status `success`

#### Scenario: No source available renders its reason

- **WHEN** a dependency has no downloadable source
- **THEN** its entry renders `- Maven:group:name:1.0 — no source available` and its recorded reason is `NO_SOURCE_AVAILABLE`

#### Scenario: Attempted download failures map to DOWNLOAD_FAILED

- **WHEN** a dependency's source download is attempted and fails
- **THEN** the recorded reason is `DOWNLOAD_FAILED`

#### Scenario: No-source classification uses only bounded ORT boundary prefixes

- **WHEN** an ORT `DownloadException` is classified at the downloader boundary
- **THEN** the classification inspects only the transitively collected suppressed messages against the two bounded prefixes, classifies `NO_SOURCE_AVAILABLE` only when the set is non-empty and every message matches, and no text outside this boundary check is ever parsed for classification

#### Scenario: Mixed provenance failures are download failures

- **WHEN** one source origin is absent but another origin's download was attempted and failed
- **THEN** the recorded reason is `DOWNLOAD_FAILED`

#### Scenario: Materialize failures are partial with reason INTERNAL

- **WHEN** a dependency's materialize/link stage fails after a successful download
- **THEN** the sync completes with that dependency recorded as `FailedDependency(id, INTERNAL)`, the partial link state is removed best-effort, and no other dependency is affected

#### Scenario: Non-download-stage failures remain terminal

- **WHEN** a terminal stage (analysis, pre-flight validation, barrier, lock timeout, manifest write) fails
- **THEN** the whole sync fails and no `FailedDependency` entries are recorded for it

#### Scenario: Metadata-only packages remain silent successes

- **WHEN** a dependency is metadata-only
- **THEN** it is listed among synced dependencies with an empty source directory and does not appear in `failedDependencies`

#### Scenario: Old-format manifests are unreadable

- **WHEN** a manifest written before this change is read
- **THEN** deserialization fails because the previous string list cannot decode as `FailedDependency` records, which is accepted for the bootstrapping project

#### Scenario: Build-dependency degradation is not a failed dependency

- **WHEN** best-effort supplementary `buildEnvironment` discovery fails during an otherwise successful sync
- **THEN** no `FailedDependency` entries are recorded for the degradation, the `failedDependencies:` block is not appended, and the failure surfaces as `isError=false` with `structuredContent.warning` per the `Path-Free Error Surface for sync_dependencies` requirement
