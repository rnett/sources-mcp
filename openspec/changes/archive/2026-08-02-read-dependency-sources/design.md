## Context

The existing MCP server exposes `sync_dependencies` and `check_dependencies`, and `SourcesViewService` already owns dependency analysis, source materialization, and session-view lifecycle. The requested Phase 3 capability is named for consuming sources, but it is not a pure read: it may run ORT, download into CAS, create session-view directories, and update caches. The materializing behavior is disclosed explicitly because the read-oriented name could otherwise mislead callers. The tool must not duplicate synchronization logic or introduce a second cache. The design is constrained by the approved tool contract and the repository's filesystem, coroutine, sanitization, and single-scan invariants.

## Goals / Non-Goals

**Goals:**

- Add `ReadSourcesTools` with the `read_dependency_sources` MCP contract and exact annotations `ToolAnnotations(title=null, readOnlyHint=false, destructiveHint=true, idempotentHint=false, openWorldHint=true)`.
- Disclose in the tool description that this read-named operation materializes state: a cache miss runs ORT analysis, downloads sources to CAS, creates session-view directories, and updates caches; `CACHED` reuses when possible but materializes on miss, and `FULL_REFRESH` forces re-analysis/re-download and a new view generation. Retain the name for source-consumption discoverability while warning about the misleading pure-read expectation.
- Validate `projectRoot` in the required order: if length is greater than 4096, return `projectRoot exceeds 4096 characters`; otherwise if it is not absolute, return `projectRoot must be an absolute path`; otherwise if it is UNC or non-local, return `projectRoot must be a local path (UNC paths are not supported)`. These messages contain no path and validation occurs before filesystem access or service execution.
- Reuse `SourcesViewService.sync()` with `SyncMode.CACHED` when `forceRefresh=false` and `SyncMode.FULL_REFRESH` when `forceRefresh=true`. Do not expose `REFRESH_ANALYSIS` or `REDOWNLOAD_SOURCES`.
- Apply omitted or empty scopes as all scopes. For non-empty scopes, retain the existing predicate unchanged: include iff `depScope == userScope || depScope.endsWith(":$userScope")`. Thus `implementation` and `:app:implementation` are included for `implementation`, while `:app:testImplementation` and `:app:api` are excluded.
- Render only the existing sync fields `viewPath`, `sessionId`, `createdAt`, `depHash`, `dependencyCount`, and `scopes`, plus `sourcesRoot = SessionView.sourcesDir` as the actual read root. Do not render `baseDir`, a project renderer, per-file fields, or fresh/reused booleans.
- Add up to 200 dependency coordinates ordered by locale-independent ordinal comparison. If `dependencyCount > 200`, append exactly `… (+{dependencyCount - 200} more; use search tools to locate specific sources)`. For zero dependencies, emit `No dependency sources available.` and succeed.
- Preserve cancellation, sanitize execution failures, support schema/parameter errors where the SDK permits, register the tool in `SourcesMcpServer.connect()`, and test the protocol list/invoke path.

**Non-Goals:**

- No changes to `sync_dependencies`, `check_dependencies`, `SourcesViewService` internals, ORT discovery, search/indexing, ecosystem filtering, or parallelism.
- No new cache or alternate view representation, direct subprocess, `runBlocking`, second `findManagedFiles()` call, migration, main-spec synchronization, apply/archive operation, or backward-incompatible API change.
- Runtime loading of the new skill is out of scope and must not block this change.

## Decisions

### Reuse the existing view service contract

The tool delegates to the existing `SourcesViewService.sync()` rather than reproducing dependency analysis or source linking. Implementation must confirm the exact sync return contract, view-root ownership, and mode behavior before coding. The implementation-facing documentation and skill must record the confirmed contract without changing the approved decisions above.

### Use one explicit input contract

The tool accepts required `projectRoot`, optional `scopes`, and optional `forceRefresh=false`; it accepts no ecosystem or parallelism parameters. Validation is ordered and exact: length greater than 4096 takes precedence, then non-absolute, then UNC/non-local. Blank input is invalid without weakening those ordered checks. No invalid input reaches filesystem operations or synchronization.

### Use existing scope matching

For each user scope, a dependency is included iff `depScope == userScope || depScope.endsWith(":$userScope")`. This is intentionally not an exact-only comparison because sync internals are excluded from the change. The tool and its documentation state this predicate verbatim and tests distinguish included Gradle suffixes from excluded sibling scopes.

### Use explicit sync modes and existing freshness fields

`forceRefresh=false` routes to `SyncMode.CACHED`; `forceRefresh=true` routes to `SyncMode.FULL_REFRESH`. `REFRESH_ANALYSIS` and `REDOWNLOAD_SOURCES` are not exposed. Freshness is represented only by existing `createdAt` (which may predate the call under `CACHED`) and `depHash`; no fresh/reused booleans are added and no second managed-file scan is allowed.

### Render a bounded source-root result

Successful results use the existing renderer fields and expose the absolute session-view path deliberately. `sourcesRoot` points to `SessionView.sourcesDir`, not `baseDir`. Coordinates are bounded to 200 and sorted with locale-independent ordinal lexicographic ordering. The exact truncation suffix is used for counts over 200, and zero dependencies produce a successful ready result with `No dependency sources available.`. Search/index guidance explicitly states that search/index is unavailable.

### Preserve error and coroutine boundaries

Parameter failures use MCP schema/parameter errors where supported. Service failures become `isError=true` results with actionable messages that contain no absolute filesystem paths. `CancellationException` is rethrown, and the tool performs no direct subprocess calls or `runBlocking`.

### Register and document the additive tool

`ReadSourcesTools` is constructed with the same `SourcesViewService` instance used by the existing tools and registered from `SourcesMcpServer.connect()`. Protocol tests verify that the new tool is listed and callable while existing tools remain available. Implementation creates `src/main/skills/read-dependency-sources/SKILL.md` with valid frontmatter, routing description, and parity with the tool contract; runtime skill loading is explicitly non-blocking.

## Risks / Trade-offs

- [Existing contract mismatch] -> Confirm the service result, source-root ownership, sync modes, and scope predicate before coding; stop if repository facts conflict with the approved design.
- [Path disclosure] -> Expose `viewPath` and `sourcesRoot` only on success as required, and sanitize all failure messages before returning them.
- [Unbounded output] -> Use fixed fields, ordinal sorting, the 200-coordinate cap, and the exact truncation suffix rather than serializing the full dependency graph.
- [Refresh duplication] -> Route through the existing sync service and verify mode selection, output absence of unsupported modes/booleans, and the single managed-file scan invariant.
- [Protocol or documentation drift] -> Add list-and-invoke integration coverage, run `:updateToolsList`, update the workflow documentation, and verify skill existence/reference/parity without making runtime loading a prerequisite.
