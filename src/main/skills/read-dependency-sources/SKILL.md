---
name: read-dependency-sources
description: Materialize or reuse dependency sources through the read_dependency_sources MCP tool, then inspect the returned source view. Use when an agent needs dependency implementation files; do not use for project-only code or when a pure read with no filesystem or network side effects is required.
---

# Read Dependency Sources

Call `read_dependency_sources` with a nonblank absolute local `projectRoot` of at most 4096 characters. UNC paths are not supported. Optional `scopes` use OR logic: a dependency scope is included iff `depScope == userScope || depScope.endsWith(":$userScope")`; omitted or empty scopes include all dependencies.

Despite its read-oriented name, this tool materializes state. With `forceRefresh=false`, `CACHED` reuses a valid view when possible, but a cache miss runs ORT analysis, downloads sources to CAS, creates session-view directories, and updates caches. With `forceRefresh=true`, `FULL_REFRESH` forces re-analysis, re-download, and a new view generation. The registered annotations are exactly `readOnlyHint=false`, `destructiveHint=true`, `idempotentHint=false`, and `openWorldHint=true`.

Use `sourcesRoot` (the `SessionView.sourcesDir`, never `baseDir`) as the filesystem root. The result also provides `viewPath`, `sessionId`, `createdAt`, `depHash`, `dependencyCount`, and applied `scopes`. It lists at most 200 dependency coordinates in ordinal lexicographic order; larger results end with `… (+N more; use search tools to locate specific sources)`, and an empty view reports `No dependency sources available.`.

Search/index is unavailable in this server. Search the returned junction/symlink tree with filesystem tools that follow links, such as `rg --follow`, `fd --follow`, or a source-reading tool configured to follow links.
