# Dependency Source Tool Workflow

Dependency source views are managed through four MCP tools. Use `read_dependency_sources` when the goal is to consume source files directly; use the explicit check/sync pair when a caller needs separate freshness control; use `show_active_config` to see which ORT configuration files are in effect.

## Direct Read Workflow

`read_dependency_sources(projectRoot, scopes?, forceRefresh?)` materializes or reuses a session view and returns its source root. Despite its read-oriented name, it is not a pure read. With `forceRefresh=false` (the default), `CACHED` reuses a valid view when possible, but a cache miss runs ORT analysis, downloads sources to CAS, creates session-view directories, and updates caches. With `forceRefresh=true`, `FULL_REFRESH` forces re-analysis, re-download, and a new view generation.

`projectRoot` must be a nonblank absolute local path no longer than 4096 characters; UNC paths are unsupported. Omitted or empty `scopes` include every dependency. For non-empty scopes, inclusion is exactly `depScope == userScope || depScope.endsWith(":$userScope")`, so `implementation` and `:app:implementation` match `implementation`, while `:app:testImplementation` and `:app:api` do not.

The result contains `viewPath`, `sourcesRoot`, `sessionId`, `createdAt`, `depHash`, `dependencyCount`, and `scopes`. Both path fields identify `SessionView.sourcesDir`, not the session `baseDir`. Up to 200 dependency coordinates are listed in ordinal lexicographic order; larger results append `… (+N more; use search tools to locate specific sources)`. A view with no dependencies succeeds with `No dependency sources available.`. Partial per-dependency failures remain successful and append `failedDependencies:` entries as `- <coordinate> — <reason phrase>`; metadata-only packages are silent successes. Success `structuredContent` includes `status: "success"` and typed failed-dependency records. Search/index is unavailable in the server, so inspect `sourcesRoot` with filesystem tools that follow links.

Every tool error is exactly `Error: <message>` followed by `Hint: <recovery hint>` in one text result. Its `structuredContent` contains `status: "error"`, a stable `errorCode`, the bare `message`, and the static path-free `hint`; clients should branch on `errorCode`, not parse text.

The implementation-facing workflow is also documented in `src/main/skills/read-dependency-sources/SKILL.md`.

## Explicit Freshness Workflow

```
check_dependencies(projectRoot, scopes?)
    |
    |-- fresh: true --> use the existing view
    |
    `-- fresh: false or viewExists: false
            |
            `-- sync_dependencies(projectRoot, scopes?, fresh?, redownload?)
                    |
                    `-- returns viewPath --> inspect with filesystem tools
```

### `check_dependencies(projectRoot, scopes?)`

This lightweight read-only check hashes dependency declaration files without downloads or ORT analysis. It returns `viewExists`, `fresh`, `age`, `depHash`, `currentDepHash`, `dependencyCount`, `scopes`, and reasoned `failedDependencies`. There is no `error:` block.

The optional `scopes` array selects which synced view is checked by exact, case-sensitive, order-insensitive set equality: only a view synced under exactly that scope-set identity is examined. Omitted or empty `scopes` check the newest view regardless of scope variant. The rendered `scopes` field reflects the matched view's stored scopes sorted and comma-joined, `(all)` for an unscoped view, and `N/A` when no view matched. If no view matches a non-empty scope set, the final success-path hint tells the caller to run `sync_dependencies` with the same deterministically sorted scopes.

### `sync_dependencies(projectRoot, scopes?, fresh?, redownload?)`

This explicit freshness sync point analyzes the project, downloads source artifacts, and creates the session view. `projectRoot` must be a nonblank absolute local path of at most 4096 characters; relative and UNC paths are rejected before filesystem access. Analyzer precondition errors are exact and path-free, while unexpected failures return a fixed internal-error message; all errors carry the shared two-line recovery hint and structured error code, while full project paths appear only in server logs. `fresh=true` forces ORT re-analysis while reusing cached downloads; `redownload=true` forces source downloads. It returns the source `viewPath` and manifest metadata. Per-dependency download or materialization failures keep `isError=false` and appear in the text and structured `failedDependencies` records with `NO_SOURCE_AVAILABLE`, `DOWNLOAD_FAILED`, or `INTERNAL` reasons.

## Inspect the Source View

The returned directories contain symlinks or Windows junctions. Filesystem tools must follow them, for example:

```
rg --follow "MyClass" <sourcesRoot>
fd --follow "*.kt" <sourcesRoot>
```

## ORT Configuration Files

ORT configuration is provided by files on disk, not by ORT field-mirror parameters on the tools. Every sync auto-discovers the effective config with the probe orders `GLOBAL_PROBE_ORDER = [config.yml, config.yaml]` under the ORT data dir and `REPO_PROBE_ORDER = [.ort.yml, .ort.yaml, .ort/config.yml, .ort/config.yaml]` under the project root. The ORT data dir resolves to the `ORT_CONFIG_DIR` environment variable when set, else the default ORT data dir (`~/.ort`). The first existing candidate wins; when multiple candidates exist the ranked-first wins and a collision warning (`GLOBAL_YML_COLLISION` / `REPO_ALT_COLLISION`) is recorded once per sync. There is no parent-directory walk — only the project root is probed.

To customize analysis, edit `.ort.yml` (repo) or `config.yml` (global) on disk and run the sync again. `read_dependency_sources`, `sync_dependencies`, and `show_active_config` accept optional sparse path overrides `ortConfigFile` / `ortRepoConfigFile` (validated absolute paths, taking precedence over discovery). Call `show_active_config(projectRoot)` to verify which files are active and why — it returns the resolved global/repo file paths, mtimes, sources, env snapshot hash, deduped warnings, effective analyzer summary, and cache key, with secrets redacted.

---

Per-tool reference: [`read_dependency_sources`](read_dependency_sources.md), [`check_dependencies`](check_dependencies.md), [`sync_dependencies`](sync_dependencies.md), [`show_active_config`](show_active_config.md).

