# Dependency Analysis Spec

## Purpose

The purpose of this capability is to provide comprehensive dependency analysis across various ecosystems using the OSS Review Toolkit (ORT).
## Requirements
### Requirement: Analyze Project Root

The system SHALL accept a project root path and perform a dependency analysis using ORT.

#### Scenario: Successful Analysis

- **WHEN** a valid project root (e.g., a directory with a `build.gradle.kts` or `package.json`) is provided
- **THEN** the system SHALL return a path to a generated ORT result file

### Requirement: Support Multiple Ecosystems

The system SHALL support analysis for common package managers, specifically Gradle and NPM.

#### Scenario: Analyze Gradle Project

- **WHEN** a Gradle project root is provided to the analyzer
- **THEN** the analyzer SHALL successfully identify the project's dependencies and include them in the result

#### Scenario: Analyze NPM Project

- **WHEN** an NPM project root is provided to the analyzer
- **THEN** the analyzer SHALL successfully identify the project's dependencies and include them in the result

### Requirement: Handle Analysis Failures

The system SHALL throw an informative exception if the dependency analysis fails to complete. Exception messages that can reach MCP clients SHALL NOT contain absolute filesystem paths (Invariant #24): project-root precondition failures SHALL use exact path-free messages, and full paths SHALL appear only in server-side log output.

#### Scenario: Invalid Project Root

- **WHEN** an empty directory or a non-existent path is provided as a project root
- **THEN** the system SHALL throw an `IllegalArgumentException` whose message contains no absolute filesystem path

#### Scenario: Non-existent root message is exact and path-free

- **WHEN** `analyzeDependencies` is called with a directory that does not exist
- **THEN** the exception message SHALL be exactly `projectRoot does not exist`, and the full path SHALL appear only in server-side log output

#### Scenario: Non-directory root message is exact and path-free

- **WHEN** `analyzeDependencies` is called with a path that exists but is not a directory
- **THEN** the exception message SHALL be exactly `projectRoot is not a directory`

### Requirement: Dependency Analysis Execution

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

### Requirement: Path-Free Error Surface for sync_dependencies

The `sync_dependencies` tool SHALL validate `projectRoot` with the exact ordered contract shared with `read_dependency_sources` and `check_dependencies`:
0. a missing arguments object SHALL return the `NO_ARGUMENTS` error, and an absent or blank `projectRoot` SHALL return the `PROJECT_ROOT_BLANK` error; both are checked before validation and without raising an exception
1. `projectRoot exceeds 4096 characters` → error
2. `projectRoot must be an absolute path` → error
3. `projectRoot must be a local path (UNC paths are not supported)` → error

Validation is path-free (no filesystem access before validation); relative roots SHALL be rejected rather than resolved against the server working directory. Validation failures, blank/missing `projectRoot`, and analyzer precondition failures SHALL be returned to the client with `isError=true` following the Structured Error Response Contract: exactly one `TextContent` rendered `Error: <message>\nHint: <hint>` plus `structuredContent` carrying `status: "error"`, a compile-time `errorCode` mapped by exception type through the shared exhaustive typed-failure mapping, the bare `message`, and the `hint` — e.g., `Error: projectRoot exceeds 4096 characters`, `Error: projectRoot must be an absolute path`, `Error: projectRoot must be a local path (UNC paths are not supported)`, `Error: 'projectRoot' is required and must not be blank.`, `Error: projectRoot does not exist`, `Error: projectRoot is not a directory`, `Error: projectRoot contains no supported projects`. Error codes SHALL map: missing arguments object → `NO_ARGUMENTS`; absent or blank `projectRoot` → `PROJECT_ROOT_BLANK`; length → `PROJECT_ROOT_TOO_LONG`; relative → `PROJECT_ROOT_NOT_ABSOLUTE`; UNC → `PROJECT_ROOT_UNC_UNSUPPORTED`; non-existent root → `PROJECT_ROOT_NOT_FOUND`; non-directory root → `PROJECT_ROOT_NOT_DIRECTORY`; no supported projects → `PROJECT_ROOT_NO_SUPPORTED_PROJECTS`; barrier busy → `SERVER_BUSY`; analysis-execution failure → `ANALYSIS_FAILED` (ORT-generated text stays server-side); every other execution failure → `INTERNAL_ERROR` with the tool's existing fixed fallback message (`Internal error while syncing dependencies. Check server logs for details.`) and SHALL be logged server-side with full path context. `CancellationException` SHALL be rethrown before any error mapping (Invariant #25). No client-visible error message SHALL contain an absolute filesystem path. When synchronization succeeds but some dependencies failed to materialize, the result SHALL keep `isError=false` and follow the Partial Sync Failure Reporting contract (a `failedDependencies:` block appended to the success output plus success `structuredContent`). `isError=true` and `INTERNAL_ERROR` apply ONLY to fatal view-creation failures: manifest write, CAS/indexing, or an Analyzer crash. Best-effort supplementary `buildEnvironment` discovery is non-fatal and SHALL NOT set `isError=true` and SHALL NOT produce `INTERNAL_ERROR`: when supplementary build-dependency discovery fails (non-zero exit, timeout, missing wrapper, network or daemon failure, or parse failure), the system SHALL return `isError=false`, produce the view with the full ORT analysis preserved and the manifest written, and emit a sanitized warning in BOTH `structuredContent.warning` (machine-readable) and human text stitched above the view output, rendered `Warning: Gradle build dependencies unavailable (<reason>): <sanitized>` where `<reason>` is `NO_GRADLE`, `TIMEOUT`, `NETWORK`, or `PARSE` and `<sanitized>` contains no absolute filesystem path. Supplementary failures SHALL NOT populate the `failedDependencies:` block (that block is reserved for materialization failures per the `Partial Sync Failure Reporting` requirement). The full path-qualified failure is logged server-side only (Invariant #24).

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

### Requirement: Synthetic Build Scopes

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

### Requirement: Supplementary Manifest Tagging

The `ViewManifest` SHALL include an `isSupplementary` boolean on build-provenance entries: a `ViewDependency` SHALL carry `isSupplementary: Boolean` (default `false`), and the `ViewManifest` SHALL record whether the view includes supplementary dependencies (e.g., an `isSupplementary`/`hasSupplementary` flag). Packages synthesized from `buildEnvironment` are tagged `isSupplementary = true` via `supplementaryIds`/`ViewDependency.isSupplementary` regardless of gating (always-on discovery); their `Identifier.type` is `Maven` with `purl` `pkg:maven/<group>/<name>@<version>`, `binaryArtifact = sourceArtifact = vcs = EMPTY`, and description `Gradle buildscript classpath (supplementary, buildEnvironment)`. Manifest deserialization SHALL validate all new boolean fields with the same strictness as existing schema fields, and any string sourced from `python-inspector` or a supplementary service SHALL pass the same safety validation applied to `projectRoot` (UNC rejection, length bounds) before being used in `Path.of`, `Files.list`, or `resolve` (Invariant #17). In-memory maps of parsed plugin/build-script coordinates SHALL be bounded (Invariant #30).

#### Scenario: Supplementary dependencies are distinguishable

- **WHEN** a view manifest records a build-provenance dependency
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

### Requirement: Caching Dependency Results

The `DependencyCacheService` SHALL cache the results of dependency analysis based on a SHA-256 hash of the managed files' contents to speed up subsequent runs on unchanged projects. It MUST only hash actual files, ignoring any directories that might be erroneously included in the `ManagedFileInfo`. The cache key SHALL hash only actual files: directory entries in `ManagedFileInfo` MUST NOT affect the key. The cache key SHALL be invariant to input ordering (files hashed sorted by absolute path, managers sorted by descriptor id).

#### Scenario: Cache Hit

- **WHEN** the same project directory is analyzed multiple times without changes
- **THEN** the analyzer retrieves the `OrtResult` from the cache instead of re-running ORT

#### Scenario: Cache Miss on File Modification

- **WHEN** a managed file (e.g., `pom.xml`) is modified
- **THEN** the analyzer re-runs ORT and updates the cache with the new result

#### Scenario: Directory entries do not affect the key

- **WHEN** a manager's file list gains or loses directory entries
- **THEN** the SHA-256 key is unchanged relative to the file-only list

#### Scenario: Directory-only entries equal the empty list

- **WHEN** a manager's entries are directories only
- **THEN** the key equals the key for that manager with an empty file list

#### Scenario: Key is invariant to file order

- **WHEN** the same files are supplied in reversed order
- **THEN** the key is identical

### Requirement: Scope-Aware Staleness Check via check_dependencies

The system SHALL provide an MCP tool `check_dependencies` that performs a lightweight, scope-aware staleness check for a project's synced dependency source view without downloads or analysis. The tool SHALL expose a required nonblank `projectRoot` and an optional `scopes` array selecting which synced view is checked.

**Tool Signature:**

```
check_dependencies(
  projectRoot: String,        # Required. Absolute path to the project root directory.
  scopes?: String[]           # Optional scope set. Omitted/empty = newest view regardless of scope variant.
) → {
  viewExists: Boolean,       # Whether a matching view exists
  fresh: Boolean,            # stored depHash == currentDepHash
  age: String?,              # ISO-8601 duration since view creation (null if no view)
  depHash: String?,          # Stored hash from manifest (null if no view/manifest)
  currentDepHash: String,    # Freshly computed hash of declaration files
  dependencyCount: Int?,     # Dependencies in the stored manifest
  scopes: String             # Matched view's scopes, sorted & comma-joined; (all) or N/A
}
```

**Annotations:** `readOnlyHint=true`, `destructiveHint=false`, `idempotentHint=true`.

The tool SHALL remain lightweight: it MUST NOT run ORT analysis or download sources. It only hashes declaration files and reads manifests.

The check SHALL be served through a single `check` entry point owned by a dedicated staleness-check component behind the sync service; the service signature `check(projectRoot: Path, scopes: Set<String> = emptySet()): StalenessCheck` and the `StalenessCheck` result shape are unchanged. The check SHALL gather eligible candidates from both view layers (the in-memory scope-keyed cache and the on-disk scan) through one shared scan path. Every path string deserialized from an on-disk manifest SHALL pass the manifest safety guard — UNC-prefix rejection (`\\` and `//`), the 4096-character length limit, and the absolute-local-path requirement — before any `Path.of`, `Files.list`, or `resolve` construction (Invariant #17); the guard SHALL be implemented once and shared by every manifest-scanning code path, so `check()` never constructs filesystem operations from unvalidated manifest data.

`projectRoot` SHALL be validated with the exact ordered contract of `read_dependency_sources`:
1. `projectRoot exceeds 4096 characters` → error
2. `projectRoot must be an absolute path` → error
3. `projectRoot must be a local path (UNC paths are not supported)` → error

Validation is path-free (no filesystem access before validation); the ordered messages are exact and surfaced with `isError=true`.

Scope entries SHALL be opaque case-sensitive strings: no blank rejection, no validation against the project's scope universe. Duplicates SHALL be deduped (set semantics), order-insensitive, case-sensitive. There is no wildcard value.

#### Scenario: Check is cheap

- **WHEN** `check_dependencies` is called
- **THEN** no downloads are initiated and no ORT analysis is performed (only manifest reading and dep-file hashing)

#### Scenario: Ordered root validation

- **WHEN** `check_dependencies` is called with a 4097-character root, a relative root, or a UNC root
- **THEN** the server returns the corresponding exact message (`projectRoot exceeds 4096 characters` / `projectRoot must be an absolute path` / `projectRoot must be a local path (UNC paths are not supported)`) with `isError=true`

#### Scenario: Unknown scope is not an error

- **WHEN** `check_dependencies` is called with a scope name that was never synced
- **THEN** the server returns `viewExists: false`; if a view was synced under that name it returns that view (possibly zero-dependency)

#### Scenario: Manifest path strings are guarded before resolution

- **WHEN** an on-disk manifest contains a `projectRoot` that is UNC-prefixed, longer than 4096 characters, or not an absolute local path
- **THEN** the view is excluded from candidates and no `Path.of`, `Files.list`, or `resolve` is constructed from the raw string

### Requirement: View Selection Uses Exact Scope-Set Identity

When `scopes` is non-empty, the system SHALL select only a view whose stored manifest scope set EQUALS the requested set exactly (case-sensitive, order-independent set equality). Views synced for the same project with any other scope selection — including the all-scopes view — MUST NOT be considered. When `scopes` is omitted/empty, every scope variant for the project SHALL be eligible.

Eligible candidates SHALL be gathered from BOTH view layers before a winner is selected:
1. In-memory cache: entries whose normalized project root matches the request and whose view directory still exists (entries whose directory is missing are evicted, as in `getValidCachedView`; a check SHALL NOT add entries). When `scopes` is non-empty, only entries whose manifest scope set equals the requested set are eligible.
2. On-disk scan: view directories under the views root whose manifest passes the existing safety validation, whose resolved project root matches, and — when `scopes` is non-empty — whose manifest scope set equals the requested set.

Candidates from both layers that share a `sessionId` denote the same view and SHALL be collapsed to a single candidate; if a cached manifest and the on-disk manifest ever disagree, the on-disk manifest is authoritative.

A single deterministic winner SHALL be selected from all eligible candidates — never by layer priority. The winner is the candidate with the greatest `(timestamp, sessionId)` comparison key, where:
- timestamps are parsed to `java.time.Instant` and compared chronologically; raw ISO-8601 strings MUST NOT be compared lexicographically (mixed-precision instant strings such as `T00:00:00Z` vs `T00:00:00.500Z` do not sort chronologically as strings);
- a manifest whose timestamp cannot be parsed ranks as `Instant.EPOCH` (oldest), so it is selected only when no better candidate exists;
- equal timestamps are broken by lexicographically greater `sessionId`; sessionIds are unique per view, so the order is total and exactly one winner exists.

When no candidate is eligible, the result SHALL be `viewExists: false`. A check call SHALL NOT populate the in-memory cache.

**Scope matching transparency (Invariant #32):** the stored scopes are the filters requested at sync time. Dependency-level inclusion during that sync is `depScope == userScope || depScope.endsWith(":$userScope")`, OR-combined across requested scopes — the same predicate as `read_dependency_sources`. The suffix form is a documented deviation from exact match: it is case-sensitive, anchored at a `:` boundary (a recorded `app:implementation` matches requested `implementation`; a recorded `implementationx` does not), and it is not exact equality. An empty requested scope set SHALL mean no filtering (every dependency is included). View selection does NOT use that predicate; it keys on exact scope-set identity (`ViewCacheKey`/`ViewManifest.scopes`).

#### Scenario: Scoped check selects identically-scoped view

- **WHEN** `check_dependencies` is called with `scopes = ["devDependencies"]` and both an all-scopes view and a `devDependencies`-scoped view exist
- **THEN** the server returns the identically-scoped view's `dependencyCount`/`scopes`, not the all-scopes view

#### Scenario: Only all-scopes view exists

- **WHEN** `check_dependencies` is called with `scopes = ["devDependencies"]` but only an all-scopes view exists for the project
- **THEN** the server returns `viewExists: false`

#### Scenario: Scope-set identity is order- and case-sensitive

- **WHEN** `check_dependencies` is called with `scopes = ["b", "a"]` for a project synced with `["a", "b"]`
- **THEN** the server matches the view; calling with `scopes = ["A", "b"]` does NOT match a view synced `["a", "b"]`

#### Scenario: Deleted view directory with live cache entry

- **WHEN** `check_dependencies` is called and an in-memory cache entry exists for the exact scope-set but the view directory has been deleted
- **THEN** the server returns `viewExists: false`

#### Scenario: Check does not populate the cache

- **WHEN** `check_dependencies` is called
- **THEN** the in-memory cache is left unpopulated (check has no side effect of caching)

#### Scenario: Newest view wins across cache and disk

- **WHEN** `check_dependencies` is called and an older view for the matching scope selection is held in the in-memory cache while a newer view with the same scope selection exists on disk (e.g., synced by another process, or its cache entry was evicted)
- **THEN** the server selects the newer on-disk view; the cache MUST NOT shadow a newer on-disk generation (same rule for scoped and empty-scope lookups)

#### Scenario: Multiple on-disk generations with the same scope set

- **WHEN** several on-disk views share the exact requested scope set
- **THEN** the server selects the one with the greatest parsed manifest timestamp

#### Scenario: Timestamp tie is broken deterministically

- **WHEN** two eligible candidates carry identical parsed timestamps
- **THEN** the candidate with the lexicographically greater `sessionId` wins, and repeated checks return the same winner

#### Scenario: Timestamps compare chronologically, not as strings

- **WHEN** one eligible manifest timestamp is `…T00:00:00Z` and another is `…T00:00:00.500Z`
- **THEN** the `…T00:00:00.500Z` view wins (chronological instant comparison)

#### Scenario: Suffix scope matching is transparent

- **WHEN** a dependency's recorded scopes contain `app:implementation` and the requested scope set is `["implementation"]`
- **THEN** the dependency is included during sync because of the documented suffix rule `depScope.endsWith(":$userScope")`, and a recorded scope such as `implementationx` is NOT included because the match is case-sensitive and anchored at the `:` boundary

### Requirement: Scope-Aware Check Result Rendering

The system SHALL render the check result with `viewExists`, `fresh`, `age`, `depHash`, `currentDepHash`, `dependencyCount`, a `scopes` field, plus a `failedDependencies:` block when present; there is no `error:` block. The `scopes` field SHALL render the matched view's stored scopes sorted and comma-joined, `(all)` for an unscoped view, and `N/A` when no view matched. The result SHALL be `fresh` iff stored `depHash == currentDepHash`; if the hash cannot be computed, `currentDepHash` SHALL render empty and the view fields SHALL render `N/A`/false (not an error). Failed-dependency entries SHALL render as `<id> — <reason phrase>` (e.g., `- Maven:group:name:1.0 — no source available`), where the tool-layer renderer maps `FailedDependency.reason` to its phrase via the shared exhaustive reason-phrase mapping; the service layer SHALL return `FailedDependency` records and SHALL NOT render phrases. When `viewExists` is `false` and the requested scope set is non-empty, the result SHALL keep `isError=false` and SHALL append the scope-mismatch hint to the same single `TextContent`, after a blank line, as the final line of the rendered output, exactly as `Hint: No view synced for scopes [<scopes>]; call sync_dependencies with the same scopes first.`, where `<scopes>` is the requested scope set sorted with the same case-sensitive natural ordering used for the `scopes` field and joined with `", "` (comma followed by exactly one space), and each scope value SHALL be rendered verbatim with no escaping or quoting (the bracketed list is advisory identification text for the caller that supplied the set, not a machine-parsed field); the sentence shape SHALL NOT vary with the number of scopes. An absent `scopes` argument and an empty `scopes` array both yield the empty set, and when `viewExists` is `false` with an empty requested scope set no hint SHALL be appended. The scope-mismatch hint is success-path guidance: it is not an `errorCode` hint and is not drawn from the Structured Error Response Contract hint registry.

Execution failures SHALL return `isError=true` following the Structured Error Response Contract with path-free messages. `CancellationException` SHALL propagate unchanged through the entire check path (invariant #25): the service SHALL rethrow a `CancellationException` raised during declaration-file hash computation before mapping failures — it MUST NOT be converted into the empty-hash non-error result — and the tool SHALL rethrow `CancellationException` before its generic catch. Ordinary hash-computation failures remain the specified non-error empty-hash result. Multiple scopes combine as a union/set identity for view selection; OR applies to dependency inclusion at sync time — both documented.

**Service signature:** `suspend fun check(projectRoot: Path, scopes: Set<String> = emptySet()): StalenessCheck`. `StalenessCheck` SHALL gain `scopes: Set<String> = emptySet()` (default keeps existing call sites compiling). `StalenessCheck.failedDependencies` SHALL be `List<FailedDependency>` mirroring the manifest records; `check()` passes the winning manifest's records through unchanged.

#### Scenario: Fresh scoped view

- **WHEN** `check_dependencies` is called and a matching view exists with stored `depHash == currentDepHash`
- **THEN** the response renders `viewExists: true`, `fresh: true`, `age: <duration>`, `depHash: <hash>`, `currentDepHash: <same>`, `dependencyCount: <n>`, and `scopes: <sorted, comma-joined>`

#### Scenario: Stale scoped view

- **WHEN** `check_dependencies` is called and a matching view exists but stored `depHash` differs from `currentDepHash`
- **THEN** the response renders `viewExists: true`, `fresh: false`, and differing `depHash`/`currentDepHash` values

#### Scenario: Hash computation failure

- **WHEN** `check_dependencies` is called and `currentDepHash` cannot be computed due to an I/O error
- **THEN** `currentDepHash` renders empty and the view fields render `N/A`/false (not an error)

#### Scenario: Cancellation during hash computation propagates

- **WHEN** `check_dependencies` is invoked and the coroutine is cancelled while the service computes the declaration-file hash
- **THEN** the `CancellationException` reaches the caller unchanged — the server MUST NOT return the empty-hash non-error result and MUST NOT render an `error:`/`isError` response

#### Scenario: No view matched

- **WHEN** `check_dependencies` is called and no view exists for the requested scope selection
- **THEN** the response renders `viewExists: false`, `fresh: false`, `age: N/A`, `depHash: N/A`, `dependencyCount: N/A`, and `scopes: N/A`; when the requested scope set is non-empty, the response also appends the final line `Hint: No view synced for scopes [<scopes>]; call sync_dependencies with the same scopes first.` per the requirement's deterministic serialization, and when no scopes were requested no hint line is appended

#### Scenario: Scope mismatch hint renders deterministically

- **WHEN** `check_dependencies` is called with requested `scopes` `["runtime", "compile"]` and no view exists for that scope set
- **THEN** the result keeps `isError=false` and the final rendered line is exactly `Hint: No view synced for scopes [compile, runtime]; call sync_dependencies with the same scopes first.` — the requested scopes sorted with the same case-sensitive natural ordering as the `scopes` field and joined with `", "` — and a scope value containing `,`, `[`, or `]` renders verbatim inside the brackets with no escaping

#### Scenario: Failed dependencies render with reason phrases

- **WHEN** the matched view's manifest records failed dependencies
- **THEN** the output renders one `- <id> — <reason phrase>` entry per failed dependency (e.g., `- Maven:group:name:1.0 — no source available`) and no `error:` line

#### Scenario: No error block renders

- **WHEN** a check completes with or without failures
- **THEN** the rendered output contains no `error:` line

### Requirement: Bounded Managed-File Resolution Cache

The `DependencyAnalyzer` SHALL cache ORT managed-file resolution results in a process-local, bounded, access-ordered (LRU), thread-safe in-memory cache keyed by project root, with an accompanying time-to-live (default 60 seconds). The cache SHALL hold at most a configured maximum number of entries (default 100, configurable via constructor parameter; the underlying cache clamps caps above 100 to 100) and SHALL evict least-recently-used entries when the maximum is exceeded, so memory growth stays bounded regardless of how many distinct project roots are checked during the server's lifetime (Invariant #30). Eviction and TTL expiry are correctness-safe: a missing entry is transparently re-resolved on next use. The TTL caches discovery only, meaning which files belong to the project, and never file contents. Dependency hashes are always computed from the current bytes of the files in the discovered set at hash time, so changes to already-discovered files are reflected in the hash immediately, while newly added package-manager manifest files enter the hash only at the next discovery (TTL expiry or eviction). The TTL is measured from entry insertion; a cache hit within the TTL does not extend it. If concurrent callers request the same project root while its entry is missing or expired, the callers SHALL serialize on the atomic cache-resolution protocol and the underlying managed-file resolution SHALL execute at most once per miss, with subsequent callers reusing the computed entry.

#### Scenario: Size bound is enforced
- **WHEN** managed-file resolutions are requested for more distinct project roots than the configured maximum
- **THEN** least-recently-used entries are evicted and the cache size never exceeds the configured maximum

#### Scenario: Eviction is transparent
- **WHEN** a project root's cache entry was evicted and its dependency hash is requested again
- **THEN** the analyzer re-resolves managed files and returns the same hash as before eviction for unchanged files

#### Scenario: TTL expiry triggers rediscovery
- **WHEN** a cached entry is older than the TTL and the project gained a new package-manager manifest file since caching
- **THEN** the next dependency-hash computation rediscovers managed files and the hash reflects the new manifest file

#### Scenario: Within TTL the cached discovery is reused
- **WHEN** a cached entry is within the TTL and the project gained a new manifest file since caching
- **THEN** the cached managed-file set is reused and the hash does not yet reflect the new manifest file

#### Scenario: Content changes to discovered files are immediate
- **WHEN** a cached entry is within the TTL and the contents of an already-discovered file change
- **THEN** the next dependency-hash computation reflects the new contents immediately, without waiting for TTL expiry

#### Scenario: Concurrent misses share one resolution
- **WHEN** the first of N parallel dependency-hash requests establishes a missing or expired entry and resolution is held until every request has attempted the same project root
- **THEN** releasing resolution lets all requests return the same hash and the managed-file resolution executes exactly once for the whole burst

### Requirement: Bounded View Cache with Transient Sync-Mutex Registry

The in-memory view cache and its paired per-key sync-mutex registry SHALL be owned by a dedicated view-cache manager behind the sync service and SHALL hold at most a configured maximum number of view entries (default 100, configurable via constructor parameter). Cache keys SHALL be scope-keyed: each entry is keyed by the `(normalized project root, requested scope set)` pair — a `ViewCacheKey(projectRoot, scopes)` — never by the project root alone, so views for the same project synced with different scope selections coexist in the cache without evicting or shadowing each other (Invariant #16). The per-key sync-mutex registry SHALL store a reference-counted holder for each key with registered callers. Registration SHALL atomically create or reuse the holder and increment its caller count, so every overlapping caller for one key uses the same mutex. Each registered caller SHALL decrement the count after releasing that mutex on every exit path (success, failure, or cancellation), and only the last departing caller SHALL remove the mapping (Invariant #22 ownership-limited removal). A sync call that returns early on a still-valid cached view does so before registration and neither registers nor removes an entry it never owned. Registry entries therefore exist exactly for keys with at least one registered-but-not-departed caller; registry size is bounded by concurrently active keys and nothing accumulates across quiescent periods (Invariant #30).

The view cache and the sync-mutex registry SHALL be mutated through a single eviction API — `ViewCacheManager.evictBothCaches(key)` — that removes both structures for a key atomically (Invariant #23 dual-cache coordination), so no code path removes a view entry without also applying the registry's idle-only holder rule. When a successful sync insertion exceeds the maximum, capacity eviction SHALL remove excess view-cache entries immediately. It SHALL remove a corresponding registry holder only if the holder is idle (no registered callers and unlocked) and MUST NOT remove a holder with registered callers. When `evictBothCaches(key)` is invoked while the per-key mutex has active holders or is locked, the view entry SHALL be removed immediately and the mutex entry SHALL be retained until holder exit via `withPerViewMutex` cleanup (Invariant #22 in-flight exemption); registry cleanup is eventual for that documented exemption, and the retained holder SHALL be absent after its last registered caller departs. The key SHALL also be absent from the view cache only if no later in-flight sync has legitimately reinserted a view for that key. Every eviction trigger — capacity overflow, explicit eviction, refresh-mode replacement, or stale-view removal — SHALL invoke `evictBothCaches(key)`; there SHALL be no view-cache-only eviction category, and no code path SHALL remove a view entry directly. No removal path may delete view directories or manifests from disk; evicted views remain discoverable through the on-disk scan used by `check()` and view selection. The manager SHALL expose a per-key critical-section helper so the sync path can serialize same-key callers without owning the registry internals.

#### Scenario: View cache size bound is enforced

- **WHEN** syncs for more distinct (projectRoot, scopes) keys succeed than the configured maximum
- **THEN** the in-memory view cache size never exceeds the maximum

#### Scenario: Scope-keyed views coexist without eviction

- **WHEN** the same project is synced with different scope selections (for example an all-scopes view and a `devDependencies`-scoped view) within the cache bound
- **THEN** each scope selection is cached under its own `(project root, scopes)` key and a sync for one selection does not evict, replace, or shadow the other

#### Scenario: Capacity eviction preserves in-flight serialization and eventually pairs removal

- **WHEN** a size-bound eviction is deterministically arranged to select a known view-cache key whose registry holder is idle or has registered callers
- **THEN** that exact idle holder is removed with the view entry, that exact in-flight holder remains available to all overlapping same-key callers, and the retained holder is absent after its last registered caller departs; the key is also absent from the view cache only if no later in-flight sync has reinserted a view, without changing or asserting the production eviction order

#### Scenario: Paired eviction is the single path

- **WHEN** any eviction trigger fires (capacity overflow, explicit `evictView`, refresh-mode replacement, or stale-view removal)
- **THEN** the implementation SHALL invoke `ViewCacheManager.evictBothCaches(key)`, which atomically removes the `viewCache` entry and, if the per-key sync mutex is idle, removes the `syncMutexes` entry (Inv. #23)

#### Scenario: In-flight mutex is retained

- **WHEN** `evictBothCaches(key)` is invoked while the per-key mutex has active holders or is locked
- **THEN** the view entry SHALL be removed immediately and the mutex entry SHALL be retained until holder exit via `withPerViewMutex` cleanup (Inv. #22)

#### Scenario: No view-cache-only eviction category

- **WHEN** explicit, refresh, or stale removal is invoked
- **THEN** it SHALL NOT bypass the paired API; the idle/in-flight branching above applies uniformly (supersedes legacy view-only behavior)

#### Scenario: Failed syncs do not accumulate registry entries

- **WHEN** syncs for distinct keys fail inside the sync critical section (analysis, download, or any other failure)
- **THEN** each failed registered caller decrements its holder count on exit, and after all callers for a key complete the registry holds no entry for that key and the view cache holds none either

#### Scenario: Stale-entry removal does not retain registry entries

- **WHEN** a cached view's directory no longer exists on disk and the stale entry is removed during sync revalidation or a staleness check
- **THEN** the key is absent from the view cache (or replaced by a fresh view after re-sync) and, after any registered callers for that key complete, absent from the sync-mutex registry

#### Scenario: Eviction does not affect on-disk views

- **WHEN** a view's in-memory entry is evicted
- **THEN** its view directory and manifest remain on disk and the view is still discoverable by the on-disk scan used by `check()`

#### Scenario: Overlapping same-key syncs share one mutex

- **WHEN** caller A executes, caller B is registered and waiting, A releases and completes deregistration, B remains gated inside the critical section, and only then caller C registers for the same key, including when B's known view-cache key is evicted during the overlap
- **THEN** B and C serialize through the same retained holder mutex, no replacement-mutex window permits concurrent entry, and the holder is removed only after the last registered caller departs

### Requirement: Structured Error Response Contract

The system SHALL return every tool error (`sync_dependencies`, `check_dependencies`, `read_dependency_sources`) as `isError=true` with exactly one `TextContent` rendered exactly as `Error: <message>` followed by a newline and `Hint: <hint>`, plus `structuredContent` of the shape `{"status":"error","errorCode":"<CODE>","message":"<message>","hint":"<hint>"}`. The MCP SDK 0.13.0 `CallToolResult` supports `structuredContent: JsonObject?`; no `outputSchema` is declared on any tool. Error codes SHALL be compile-time constants in a shared `ErrorCodes` registry. Codes SHALL be mapped by exception type through a single shared exhaustive mapping over the typed failure hierarchy — the sealed `ProjectRootValidationException` subtypes, the sealed `ProjectAnalysisException` subtypes, `ServerBusyException`, and `ProjectAnalysisFailedException` — with `NO_ARGUMENTS` and `PROJECT_ROOT_BLANK` mapped by direct pre-check without exceptions before validation, and every unmapped exception falling to `INTERNAL_ERROR` with the tool's fixed fallback message. No dynamic exception text SHALL be parsed anywhere in code mapping. Every code SHALL carry exactly one static, path-free recovery hint defined in the shared registry; the `hint` field and the `Hint:` line SHALL reproduce it verbatim:

- `NO_ARGUMENTS` — hint `Call the tool again with a JSON arguments object that includes 'projectRoot'.`
- `PROJECT_ROOT_BLANK` — hint `Pass 'projectRoot' as a nonblank string containing an absolute local path.`
- `PROJECT_ROOT_TOO_LONG` — hint `Shorten 'projectRoot' to at most 4096 characters and retry.`
- `PROJECT_ROOT_NOT_ABSOLUTE` — hint `Pass an absolute path for 'projectRoot', starting with '/' on Unix or a drive letter such as 'C:' on Windows, then retry.`
- `PROJECT_ROOT_UNC_UNSUPPORTED` — hint `Use a local directory instead of a UNC share; map the share to a drive letter or local path first.`
- `PROJECT_ROOT_NOT_FOUND` — hint `Check that the path exists on the machine running the server and points at the project root.`
- `PROJECT_ROOT_NOT_DIRECTORY` — hint `Point 'projectRoot' at the project's directory, not at a file.`
- `PROJECT_ROOT_NO_SUPPORTED_PROJECTS` — hint `Ensure the directory contains a supported dependency manifest (e.g. build.gradle(.kts), pom.xml, package-lock.json, Cargo.lock) and retry.`
- `ANALYSIS_FAILED` — hint `Dependency resolution reported errors. See the server logs for the analysis issues, fix the project's dependency configuration, and retry.`
- `SERVER_BUSY` — hint `Wait a few seconds and retry the same call.`
- `INTERNAL_ERROR` — hint `This is an unexpected server-side failure. Retry the call; if it persists, check the server logs.`

Only dependency coordinates and scope names may be interpolated into client-visible messages (Invariant #24 path-free). `CancellationException` SHALL be rethrown before any error mapping (Invariant #25).

#### Scenario: Error responses render exactly two lines
- **WHEN** any tool returns an error result
- **THEN** the response is `isError=true` with exactly one `TextContent` whose text is `Error: <message>` newline `Hint: <hint>`

#### Scenario: Structured payload carries the error code
- **WHEN** any tool returns an error result
- **THEN** `structuredContent` carries `status: "error"`, a registry `errorCode`, the bare `message`, and the `hint`

#### Scenario: Codes are mapped by exception type
- **WHEN** a failure arises from a typed exception
- **THEN** the `errorCode` is the registry constant selected by the exception's type in the shared exhaustive mapping, and no dynamic exception text is parsed to derive it

#### Scenario: Every error carries its registry hint
- **WHEN** any tool returns an error result
- **THEN** the `hint` field and the `Hint:` line equal verbatim the static, path-free hint registered for that `errorCode`

#### Scenario: Client-visible messages stay path-free
- **WHEN** an error is produced
- **THEN** neither the rendered text nor the structured payload contains an absolute filesystem path (Invariant #24)

#### Scenario: Cancellation is not converted to an error result
- **WHEN** the coroutine running a tool is cancelled
- **THEN** the `CancellationException` propagates unchanged rather than becoming an error result

### Requirement: Partial Sync Failure Reporting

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

