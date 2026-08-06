## MODIFIED Requirements

### Requirement: Path-Free Error Surface for sync_dependencies

The `sync_dependencies` tool SHALL validate `projectRoot` with the exact ordered contract shared with `read_dependency_sources` and `check_dependencies`:
0. a missing arguments object SHALL return the `NO_ARGUMENTS` error, and an absent or blank `projectRoot` SHALL return the `PROJECT_ROOT_BLANK` error; both are checked before validation and without raising an exception
1. `projectRoot exceeds 4096 characters` → error
2. `projectRoot must be an absolute path` → error
3. `projectRoot must be a local path (UNC paths are not supported)` → error

Validation is path-free (no filesystem access before validation); relative roots SHALL be rejected rather than resolved against the server working directory. Validation failures, blank/missing `projectRoot`, and analyzer precondition failures SHALL be returned to the client with `isError=true` following the Structured Error Response Contract: exactly one `TextContent` rendered `Error: <message>\nHint: <hint>` plus `structuredContent` carrying `status: "error"`, a compile-time `errorCode` mapped by exception type through the shared exhaustive typed-failure mapping, the bare `message`, and the `hint` — e.g., `Error: projectRoot exceeds 4096 characters`, `Error: projectRoot must be an absolute path`, `Error: projectRoot must be a local path (UNC paths are not supported)`, `Error: 'projectRoot' is required and must not be blank.`, `Error: projectRoot does not exist`, `Error: projectRoot is not a directory`, `Error: projectRoot contains no supported projects`. Error codes SHALL map: missing arguments object → `NO_ARGUMENTS`; absent or blank `projectRoot` → `PROJECT_ROOT_BLANK`; length → `PROJECT_ROOT_TOO_LONG`; relative → `PROJECT_ROOT_NOT_ABSOLUTE`; UNC → `PROJECT_ROOT_UNC_UNSUPPORTED`; non-existent root → `PROJECT_ROOT_NOT_FOUND`; non-directory root → `PROJECT_ROOT_NOT_DIRECTORY`; no supported projects → `PROJECT_ROOT_NO_SUPPORTED_PROJECTS`; barrier busy → `SERVER_BUSY`; analysis-execution failure → `ANALYSIS_FAILED` (ORT-generated text stays server-side); every other execution failure → `INTERNAL_ERROR` with the tool's existing fixed fallback message (`Internal error while syncing dependencies. Check server logs for details.`) and SHALL be logged server-side with full path context. `CancellationException` SHALL be rethrown before any error mapping (Invariant #25). No client-visible error message SHALL contain an absolute filesystem path. When synchronization succeeds but some dependencies failed to materialize, the result SHALL keep `isError=false` and follow the Partial Sync Failure Reporting contract (a `failedDependencies:` block appended to the success output plus success `structuredContent`).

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
- **THEN** the `CancellationException` reaches the caller unchanged — the server MUST NOT return the empty-hash non-error result and MUST NOT render an `error:` block or `isError` response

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

## ADDED Requirements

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
