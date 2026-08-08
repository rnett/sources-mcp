# read-sources Specification

## Purpose
TBD - created by archiving change read-dependency-sources. Update Purpose after archive.
## Requirements
### Requirement: Disclose materialization and expose exact MCP annotations

The `read_dependency_sources` tool SHALL be declared with exactly `ToolAnnotations(title=null, readOnlyHint=false, destructiveHint=true, idempotentHint=false, openWorldHint=true)`. Its tool description and the created skill SHALL state that a cache miss runs ORT analysis, downloads to CAS, creates session-view directories, and updates caches; `CACHED` reuses when possible but materializes on a miss, while `FULL_REFRESH` forces re-analysis/re-download and a new view generation. The read-oriented name is retained for source-consumption discoverability, but the disclosure SHALL warn of the misleading pure-read expectation.

#### Scenario: Tool metadata and side effects are explicit

- **WHEN** a client inspects the `read_dependency_sources` definition or the created read-sources skill
- **THEN** it observes the exact annotations and matching disclosure of materialization, cache behavior, refresh behavior, and the read-name risk

### Requirement: Read dependency sources through the MCP tool

The system SHALL expose an MCP tool named `read_dependency_sources` that accepts a required nonblank `projectRoot`, optional `scopes`, and optional `forceRefresh` defaulting to `false`. The tool SHALL validate the root before service execution using this ordered contract: if length is greater than 4096, return `projectRoot exceeds 4096 characters`; else if it is not absolute, return `projectRoot must be an absolute path`; else if it is UNC or non-local, return `projectRoot must be a local path (UNC paths are not supported)`. Omitted or empty scopes mean all scopes. For each supplied scope, include iff `depScope == userScope || depScope.endsWith(":$userScope")`.

#### Scenario: Cached mode reuses a valid view

- **WHEN** a client calls `read_dependency_sources` with a valid absolute-local `projectRoot` and `forceRefresh=false`
- **THEN** the tool invokes `SourcesViewService.sync()` with `SyncMode.CACHED`, reuses the valid existing view when available, and returns a non-error result

#### Scenario: Full refresh mode synchronizes again

- **WHEN** a client calls `read_dependency_sources` with a valid absolute-local `projectRoot` and `forceRefresh=true`
- **THEN** the tool invokes `SourcesViewService.sync()` with `SyncMode.FULL_REFRESH`, does not expose `REFRESH_ANALYSIS` or `REDOWNLOAD_SOURCES`, and returns a non-error result when synchronization succeeds

#### Scenario: Scopes default to all

- **WHEN** a client omits `scopes` or supplies an empty list
- **THEN** the tool requests all scopes and identifies the applied scope selection as all in the result

#### Scenario: Scope matching preserves the existing predicate

- **WHEN** a client supplies `implementation` as a scope
- **THEN** `implementation` and `:app:implementation` are included, while `:app:testImplementation` and `:app:api` are excluded, because inclusion is iff `depScope == userScope || depScope.endsWith(":$userScope")`

### Requirement: Render the bounded ready source-view result

On success, the tool SHALL return structured Markdown containing the existing renderer fields `viewPath`, `sessionId`, `createdAt`, `depHash`, `dependencyCount`, and `scopes`, plus `sourcesRoot = SessionView.sourcesDir` as the actual read root. It SHALL NOT use `baseDir` as the read root or add project-renderer, per-file, fresh, or reused fields. Dependency coordinates SHALL be ordered by locale-independent ordinal lexicographic ascending comparison and limited to 200 lines. If `dependencyCount > 200`, the output SHALL append exactly `… (+{dependencyCount - 200} more; use search tools to locate specific sources)`. The output SHALL state that search/index is unavailable. A project with zero dependencies SHALL succeed and emit `No dependency sources available.`.

#### Scenario: Successful result includes the approved view details

- **WHEN** cached reuse or full-refresh synchronization completes successfully for a project with dependencies
- **THEN** the non-error Markdown contains `viewPath`, `sessionId`, `createdAt`, `depHash`, `dependencyCount`, `scopes`, `sourcesRoot` pointing to `SessionView.sourcesDir`, ordinal-sorted bounded coordinates, and search/index-unavailable guidance without unsupported fields

#### Scenario: More than 200 dependencies are truncated deterministically

- **WHEN** synchronization succeeds with 201 or more dependencies
- **THEN** the output contains the first 200 coordinates in ordinal lexicographic order followed by exactly `… (+{dependencyCount - 200} more; use search tools to locate specific sources)`

#### Scenario: Zero dependencies are successful

- **WHEN** synchronization completes successfully with zero dependencies
- **THEN** the tool returns a non-error ready result with dependency count zero, emits `No dependency sources available.`, and emits no fabricated dependency entries

### Requirement: Handle invalid input and execution failures safely

The tool SHALL use schema or parameter errors for invalid inputs where supported. Before validation, a missing arguments object SHALL return the `NO_ARGUMENTS` error and an absent or blank `projectRoot` SHALL return the `PROJECT_ROOT_BLANK` error, matching the pre-checks of `sync_dependencies` and `check_dependencies`. Ordered validation SHALL produce the exact path-free messages specified above, with length taking precedence over absoluteness and absoluteness taking precedence over UNC detection. Execution failures SHALL return `isError=true` following the Structured Error Response Contract: exactly one `TextContent` rendered `Error: <message>\nHint: <hint>` plus `structuredContent` carrying `status: "error"`, a compile-time `errorCode` mapped by exception type through the shared exhaustive typed-failure mapping, the bare `message`, and the registry `hint`. Messages SHALL be actionable and SHALL NOT contain absolute filesystem paths. Every other execution failure SHALL map to `INTERNAL_ERROR` with the tool's existing fixed fallback message (`Unable to prepare dependency sources. Check server logs for details and retry.`). When synchronization succeeds but some dependencies failed to materialize, the result SHALL keep `isError=false` and follow the Partial Sync Failure Reporting contract: a `failedDependencies:` block appended to the success output plus success `structuredContent`. The tool SHALL rethrow coroutine cancellation and SHALL not invoke subprocesses directly or block coroutine threads with `runBlocking`.

#### Scenario: Ordered root validation rejects unsafe input

- **WHEN** a client supplies a 4097-character root, a relative root, a UNC root beginning `\\` or `//`, or another UNC root
- **THEN** the tool returns `isError=true` with respectively `Error: projectRoot exceeds 4096 characters`, `Error: projectRoot must be an absolute path`, or `Error: projectRoot must be a local path (UNC paths are not supported)`, each with a `Hint:` line and the matching `errorCode` (`PROJECT_ROOT_TOO_LONG` / `PROJECT_ROOT_NOT_ABSOLUTE` / `PROJECT_ROOT_UNC_UNSUPPORTED`) in `structuredContent`, without an exception, path disclosure, filesystem access, or synchronization call

#### Scenario: Missing or blank projectRoot is rejected before validation

- **WHEN** the tool is called with no arguments object, or with an arguments object whose `projectRoot` is absent or blank
- **THEN** the tool returns `isError=true` with respectively `Error: No arguments provided.` (errorCode `NO_ARGUMENTS`) or `Error: 'projectRoot' is required and must not be blank.` (errorCode `PROJECT_ROOT_BLANK`), each with its registry `Hint:` line, without an exception, path disclosure, filesystem access, or synchronization call

#### Scenario: Valid local absolute root passes validation

- **WHEN** a client supplies a valid nonblank absolute local root within the length limit
- **THEN** validation succeeds and the tool may invoke synchronization

#### Scenario: Service failure is sanitized

- **WHEN** synchronization or view reuse fails with an exception whose message contains an absolute filesystem path
- **THEN** the tool returns `isError=true` with the actionable sanitized message rendered with the `Error: ` prefix and a `Hint:` line, `structuredContent` `errorCode` `INTERNAL_ERROR`, and the absolute path omitted

#### Scenario: Cancellation propagates

- **WHEN** the coroutine running the tool is cancelled during validation or synchronization
- **THEN** cancellation propagates to the caller rather than being converted into a normal execution failure

#### Scenario: Partially failed read is a success result

- **WHEN** synchronization completes successfully with some dependencies failed to materialize
- **THEN** the tool returns `isError=false` with a `failedDependencies:` block (e.g., `- Maven:group:name:1.0 — no source available`) and `structuredContent` status `success` carrying the failed dependencies

### Requirement: View Manifest Deserialization Safety

The system SHALL ensure that view manifests are validated for structural integrity, size, and path safety before any filesystem resolution occurs.

#### Scenario: projectRoot UNC rejection
- **WHEN** `ViewStalenessChecker.scanViewManifests` deserializes `manifest.json` with `projectRoot` starting with `\\` or `//`
- **THEN** the view is marked invalid/corrupt and excluded; no `Path.of` is called on the raw string before the check; SHALL validate raw `projectRoot` before `Path.of` or `resolve`.

#### Scenario: projectRoot absolute local path requirement
- **WHEN** `projectRoot` is not a well-formed absolute local path
- **THEN** the view is marked invalid/corrupt and excluded.

#### Scenario: Dependency-count boundary
- **WHEN** the manifest dependency count equals 50,000 (`MAX_DEPENDENCIES`)
- **THEN** it is accepted; WHEN 50,001 THEN it is rejected. (Documented as scan-only requirement).

#### Scenario: projectRoot string length boundary
- **WHEN** `projectRoot` string length is ≤ 4096 characters (`MAX_PROJECT_ROOT_LENGTH`)
- **THEN** it is accepted; WHEN 4097 characters THEN it is rejected.

#### Scenario: Manifest byte-size boundary
- **WHEN** serialized manifest size is ≤ 10 MiB (`MAX_MANIFEST_SIZE = 10L * 1024 * 1024`)
- **THEN** it is accepted; WHEN it exceeds the limit THEN it is rejected/invalid. (Shared rejection domain with GC).

#### Scenario: Schema-invalid JSON rejected
- **WHEN** manifest JSON is syntactically valid but missing required fields, empty, or wrong types
- **THEN** the manifest is invalid and the view excluded.

#### Scenario: Unknown-field extension — intentional divergence
- **WHEN** a manifest is syntactically valid with all safety-governed fields well-formed but contains extra unknown fields
- **THEN** `ViewStalenessChecker.scanViewManifests` SHALL reject it (strict — strict `Json` configuration in `ViewStalenessChecker.kt`, re-verify `file:line` against HEAD at materialization) while `CasGarbageCollector.collectUnderBarrier` SHALL accept/ignore it (lenient, `ignoreUnknownKeys=true`, `CasGarbageCollector.kt:51`, collection at `CasGarbageCollector.kt:84`). This divergence is intentional and documented; it is NOT part of the parity contract. `CasGarbageCollector` and its lenient decoding are unchanged and out of scope for this change (see design.md:18).

#### Scenario: Nonexistent-but-format-valid roots do not grant validity
- **WHEN** `projectRoot` is a well-formed absolute local path that does not exist
- **THEN** the view is treated as orphan/invalid without throwing.

