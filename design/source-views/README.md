# source-views

The tools an agent calls to get a searchable tree of a project's dependency sources, and to keep it fresh. Used mid-task, usually once per project per sitting, then again only when the build changes.

## What it does

**`read_dependency_sources`** is the one-call path. Given an absolute project root and optional scopes, it analyzes the project, downloads and normalizes every dependency it doesn't have yet, and links them into a view.
- It returns `sourcesRoot` (the directory to search), `viewPath`, `sessionId`, `createdAt`, `depHash`, `dependencyCount` and the scopes. It lists up to 200 dependency coordinates, followed by a truncation line, and then a `failedDependencies` block.
- With `forceRefresh` it rebuilds everything. Otherwise it reuses a current view.
- Its name says "read", but it materializes state, so it says so. Its annotations are destructive, not idempotent and open-world.

**`check_dependencies`** is the cheap, read-only freshness check. It reports whether a view exists for exactly this scope set and whether it is still current. A view is current while the hash of the project's managed files (the build files ORT reads) is unchanged. The check never creates a view or warms a cache.

**`sync_dependencies`** creates or refreshes a view explicitly. `fresh` re-runs analysis, and `redownload` re-fetches sources even when the CAS has them.

Rules all three follow:
- **Project root.** It must be absolute, local (no UNC path) and at most 4096 characters. A relative root is rejected, not resolved against the server's directory.
- **Scopes.** They are OR'd. A dependency matches a requested scope when its scope equals it or ends with `:<scope>`. Synthetic `build:` scopes match exactly. No scopes means all.
- **Views per scope set.** A view is kept per project root and scope set. When several exist, the newest wins, across both the in-memory cache and disk.
- **Layout.** Views live in the working directory, never in the project, at `cache/views/<uuid>/sources/{ecosystem}/{namespace}/{name}/{version}`. The ecosystem prefix is always present. Each entry links into the CAS: a symlink on Unix, a junction on Windows. Agents must use tools that follow links.
- **Age-out.** Views older than 24 hours (`SOURCES_VIEW_MAX_AGE_HOURS`) are deleted by a background cleanup every 60 minutes. A deleted view is rebuilt on the next call.
- **Partial failure.** Dependencies that fail to download or normalize are listed in `failedDependencies` with a reason, and the call still succeeds.
- **Errors.** An error is two lines, `Error:` and `Hint:`, plus `structuredContent` carrying a stable `errorCode`. Messages name dependencies by coordinates, never by filesystem path.
- **Concurrency.** Download and link concurrency is bounded by `SOURCES_VIEW_PARALLELISM`, with a minimum of 1.

## Not this

- No search, index or ecosystem filter in the tools. The agent searches `sourcesRoot` itself.
- No view inside the project directory, and no `.gitignore` management.
- No ORT settings as tool parameters. Configuration is ORT's own files (see [ort-config](../dependency-analysis/ort-config/README.md)).

## Where it's heading

- Maybe, a view linked into the project (`.dependencies/`), so an agent can find sources without a call. It was deferred when the external view was chosen (see decisions).

## Notes

- The truncation line says "use search tools to locate specific sources", while the same output says search is unavailable. It means the agent's own search tools, and should say so.
- `check_dependencies` trusts that the CAS entries a view links to still exist. GC only removes unreferenced entries, but a hand-deleted CAS entry leaves a dangling link that the check won't notice.
- Left from the old roadmap's tech-debt sweep: `SourcesViewService` is still about 320 lines after its split, against the 250 the sweep aimed for. And the view cleanup's `readTimestamp()` parses the whole manifest just to read one timestamp.
