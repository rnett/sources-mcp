---
name: read-dependency-sources
description: Materialize or reuse dependency sources through the read_dependency_sources MCP tool, then inspect the returned source view. Use when an agent needs dependency implementation files; do not use for project-only code or when a pure read with no filesystem or network side effects is required.
---

# Read Dependency Sources

Call `read_dependency_sources` with a nonblank absolute local `projectRoot` of at most 4096 characters. UNC paths are not supported. Optional `scopes` use OR logic: a dependency scope is included iff `depScope == userScope || depScope.endsWith(":$userScope")`; omitted or empty scopes include all dependencies.

Despite its read-oriented name, this tool materializes state. With `forceRefresh=false`, `CACHED` reuses a valid view when possible, but a cache miss runs ORT analysis, downloads sources to CAS, creates session-view directories, and updates caches. With `forceRefresh=true`, `FULL_REFRESH` forces re-analysis, re-download, and a new view generation. The registered annotations are exactly `readOnlyHint=false`, `destructiveHint=true`, `idempotentHint=false`, and `openWorldHint=true`.

Use `sourcesRoot` (the `SessionView.sourcesDir`, never `baseDir`) as the filesystem root. The result also provides `viewPath`, `sessionId`, `createdAt`, `depHash`, `dependencyCount`, and applied `scopes`. It lists at most 200 dependency coordinates in ordinal lexicographic order; larger results end with `… (+N more; use search tools to locate specific sources)`, and an empty view reports `No dependency sources available.`. Partial per-dependency failures keep the call successful and appear under `failedDependencies:` as `- <coordinate> — <reason phrase>`; reasons are `no source available`, `download failed`, or `internal error`. Metadata-only packages are silent successes with empty source directories and never appear in `failedDependencies`.

Every tool error has exactly two text lines, `Error: <message>` and `Hint: <recovery hint>`, plus machine-readable `structuredContent` containing `status: "error"`, `errorCode`, `message`, and `hint`. Do not parse messages to identify the failure; use `errorCode`. Successful sync/read results expose `status: "success"` and structured `failedDependencies` entries.

Search/index is unavailable in this server. Search the returned junction/symlink tree with filesystem tools that follow links, such as `rg --follow`, `fd --follow`, or a source-reading tool configured to follow links.

## Scoped Freshness Check

Before consuming sources, call `check_dependencies` with the same `projectRoot` (and the same `scopes` if you plan to use a scoped view) to determine whether the view is already fresh. `check_dependencies(projectRoot, scopes?)` is a lightweight read-only check: it hashes the project's dependency declaration files and reads view manifests — no downloads, no ORT analysis.

- Omitted or empty `scopes` check the newest view regardless of scope variant.
- A non-empty `scopes` array selects the view synced under exactly that scope-set identity (case-sensitive, order-insensitive set equality). A view synced under any other scope selection — including the all-scopes view — is not considered, so check with the same scope set you intend to read.
- `fresh: true` (and `viewExists: true`) means the existing view is still valid; call `sync_dependencies` (or `read_dependency_sources`) only when `fresh: false` or `viewExists: false`.
- The result's `scopes` field reports the matched view's stored scopes (`(all)` for an unscoped view, `N/A` when no view matched).
- Failed dependencies are rendered with the same reason phrases as sync/read results; there is no separate `error:` block.
- When no view matches a non-empty requested scope set, the final `Hint:` line tells the caller to run `sync_dependencies` with those exact scopes.

This pairs with the explicit sync point: check first, then sync only when the view is missing or stale.

## ORT Configuration Files

ORT configuration is loaded from files on disk — there are no ORT field-mirror parameters on the tools. On every sync the effective config is auto-discovered with the probe orders `GLOBAL_PROBE_ORDER = [config.yml, config.yaml]` under the ORT data dir and `REPO_PROBE_ORDER = [.ort.yml, .ort.yaml, .ort/config.yml, .ort/config.yaml]` under the project root. The ORT data dir resolves to `$ORT_CONFIG_DIR` when set, else the default ORT data dir (`~/.ort`). The first existing candidate wins; if multiple candidates exist the ranked-first wins and a collision warning (`GLOBAL_YML_COLLISION` / `REPO_ALT_COLLISION`) is recorded once per sync. There is no parent-directory walk — only the project root is probed.

To customize analysis, edit `.ort.yml` (repo) or `config.yml` (global) on disk and run sync again. `read_dependency_sources`, `sync_dependencies`, and `show_active_config` also accept optional sparse overrides `ortConfigFile` / `ortRepoConfigFile` (validated absolute paths, precedence over discovery). Call `show_active_config` to verify which files are active and why: it returns the resolved global/repo file paths, mtimes, sources, env snapshot hash, deduped warnings, effective analyzer summary, and cache key, with secrets redacted.
