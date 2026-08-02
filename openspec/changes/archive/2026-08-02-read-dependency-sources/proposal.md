## Why

Consumers can currently synchronize and inspect dependency views, but they cannot request a bounded, directly usable source view through the MCP interface. A dedicated read-sources capability completes the Phase 3 workflow by exposing the existing synchronized session view while preserving the established sync and check tools.

## What Changes

- Add an additive MCP capability named `read-sources` with the `read_dependency_sources` tool.
- Register exact annotations: `ToolAnnotations(title=null, readOnlyHint=false, destructiveHint=true, idempotentHint=false, openWorldHint=true)`.
- Despite its read-oriented name, this is a materializing tool: on a cache miss it runs ORT analysis, downloads sources to CAS, creates session-view directories, and updates caches; `CACHED` reuses a valid view when possible but materializes on a miss, while `FULL_REFRESH` forces re-analysis/re-download and a new view generation.
- Accept a required nonblank absolute-local `projectRoot`, optional `scopes`, and optional `forceRefresh` (default `false`). Scope filtering uses the existing predicate verbatim: include iff `depScope == userScope || depScope.endsWith(":$userScope")`.
- Map `forceRefresh=false` to `SyncMode.CACHED` and `forceRefresh=true` to `SyncMode.FULL_REFRESH`; do not expose `REFRESH_ANALYSIS` or `REDOWNLOAD_SOURCES`.
- Reuse the existing sync renderer fields `viewPath`, `sessionId`, `createdAt`, `depHash`, `dependencyCount`, and `scopes`, and add `sourcesRoot = SessionView.sourcesDir` as the actual read root rather than `baseDir`.
- Return up to 200 dependency coordinates in locale-independent ordinal lexicographic order; if more exist, append exactly `… (+{dependencyCount - 200} more; use search tools to locate specific sources)`. Return `No dependency sources available.` for zero dependencies.
- Disclose the materializing side effects in the tool description, generated docs, and created skill; explain that the read name is intentionally retained for source-consumption discoverability but can mislead callers who expect a pure read.
- Register the new tool in the server and cover metadata, side-effect disclosure, mode routing, output boundaries, validation, cancellation, single-scan behavior, and protocol listing/invocation through focused tests.
- Update generated tool metadata, workflow documentation, and create `src/main/skills/read-dependency-sources/SKILL.md` with the same contract; runtime skill loading is out of scope and non-blocking.
- Keep `sync_dependencies` and `check_dependencies` unchanged; do not add ecosystem filtering, parallelism, search/indexing, or sync/check redesign.

## Capabilities

### New Capabilities

- `read-sources`: Read and expose a synchronized dependency source session view through the `read_dependency_sources` MCP tool.

### Modified Capabilities

- `mcp-server-bootstrap`: Extend the server's discoverable tool set and protocol coverage to include `read_dependency_sources`.

## Impact

The change affects the MCP tool layer, `SourcesMcpServer` registration, source-view service integration, protocol and unit tests, generated tool documentation, workflow documentation, and a new read-sources agent skill. It adds no dependencies, migrations, caches, or changes to existing synchronization/check behavior.
