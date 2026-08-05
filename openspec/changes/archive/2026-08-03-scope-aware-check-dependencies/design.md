# Design: Scope-Aware `check_dependencies`

## Scope & Design Intent

`check_dependencies(projectRoot, scopes?)` answers "does a view for this project with exactly this scope selection exist, and is it fresh?" It is a cheap read-only check: it hashes declaration files and reads manifests. It does **not** run ORT analysis, does **not** download sources, and does **not** re-filter individual dependencies at check time.

Non-goals (explicitly out of scope):
- No wildcard/glob scope values.
- No change to how `depHash` is computed — it stays scope-independent (SHA-256 of ALL declaration files for the project).
- No change to `sync_dependencies`, `search_sources`, roadmap-refresh, or Phase 4/5/6 items.

## Capability Delta Target

`openspec/specs/dependency-analysis/spec.md` via `## ADDED Requirements` only. The `dependency-analysis` capability has no existing `check_dependencies` requirement, so nothing is MODIFIED.

> **Pre-existing spec debt:** the archived `2026-07-26-view-directory-management` change carries an **unsynced** `sync-check-tools` delta that partially describes this behavior. It is inconsistent with the scope-exact design below and was never synced to main. It is flagged in the proposal as pre-existing debt, out of scope here.

## Requirement 1 — Scope-Aware Staleness Check via `check_dependencies`

- `check_dependencies` SHALL expose a required nonblank `projectRoot` and an optional `scopes` array selecting which synced view is checked.
- The tool SHALL remain lightweight: MUST NOT run ORT analysis or download sources.
- `projectRoot` SHALL be validated with the exact ordered contract of `read_dependency_sources`:
  1. `projectRoot exceeds 4096 characters` → error
  2. `projectRoot must be an absolute path` → error
  3. `projectRoot must be a local path (UNC paths are not supported)` → error

  Validation is path-free (no filesystem access before validation). The ordered messages are exact and surfaced with `isError=true`.
- Scope entries SHALL be opaque case-sensitive strings: no blank rejection, no validation against the project's scope universe.

**Scenarios:**
- (a) A check performs no analysis/downloads — only hashing and manifest reads.
- (b) Ordered root validation rejects a 4097-char / relative / UNC root with exact messages and `isError=true`.
- (c) An unknown scope name is not an error — `viewExists: false` if never synced, or a zero-dependency view if synced under that name.

**Tool Signature:**
```
check_dependencies(
  projectRoot: String,        # Required. Absolute path to the project root directory.
  scopes?: String[]           # Optional scope set. Omitted/empty = newest view regardless of scope variant.
) → {
  viewExists: Boolean,       # Whether a matching view exists
  fresh: Boolean,            # stored depHash == currentDepHash
  age: String?,              # ISO-8601 duration since view creation
  depHash: String?,          # Stored hash from manifest
  currentDepHash: String,    # Freshly computed hash of declaration files
  dependencyCount: Int?,     # Dependencies in the stored manifest
  scopes: String             # Matched view's scopes, sorted & comma-joined; (all) or N/A
}
```

Annotations: `readOnlyHint=true`, `destructiveHint=false`, `idempotentHint=true`.

## Requirement 2 — View Selection Uses Exact Scope-Set Identity

- When `scopes` is non-empty, SHALL select only a view whose stored manifest scope set **EQUALS** the requested set exactly (case-sensitive, order-independent set equality). Views synced for the same project with any other scope selection — including the all-scopes view — MUST NOT be considered. When `scopes` is omitted/empty, every scope variant is eligible.
- **Single total-winner rule (identical for scoped and empty-scope lookups):**
  1. Gather eligible candidates from **both** layers: validity-checked cache entries (directory still exists; dead entries evicted, never added by a check) and the on-disk manifest scan (existing safety validation + root match), each filtered by the scope rule above.
  2. Collapse candidates sharing a `sessionId` into one; the on-disk manifest is authoritative on any divergence.
  3. Winner = greatest `(timestamp, sessionId)` key: timestamps **parsed to `Instant`**, compared chronologically (never raw string comparison — mixed-precision ISO-8601 strings do not sort chronologically); unparseable timestamps rank as `Instant.EPOCH`; timestamp ties broken by lexicographically greater `sessionId`. UUID uniqueness makes the order total — exactly one winner.
  4. No eligible candidate → `viewExists: false`.
- **Decision — global-by-recency, not layer-prioritized.** Rationale: the cache is bounded (`MAX_CACHE_SIZE = 100`, arbitrary-order eviction) and multiple server processes share the views directory, so a cache-first short-circuit cannot guarantee the newest view and would let an older cached view silently shadow a newer on-disk generation — contradicting the check's newest-view promise. Reconciliation costs one directory listing plus manifest parses, already paid on every cache-miss path today, and is acceptable for a read-only, analysis-free check. The scoped O(1) cache short-circuit and the unscoped `firstOrNull` early return are removed in favor of the unified rule. This also fixes the latent on-disk selector defect: `maxByOrNull` over raw timestamp strings is replaced by chronological `Instant` comparison.
- A check call SHALL NOT populate the in-memory cache.

**Transparency note (invariant #32):** the stored scopes are the filters requested at sync time. Dependency-level inclusion during that sync is `depScope == userScope || depScope.endsWith(":$userScope")`, OR-combined across requested scopes — the same predicate as `read_dependency_sources`.

**Scenarios:**
- (a) A scoped check returns the identically-scoped view's `dependencyCount`/`scopes`, not the all-scopes view.
- (b) Only an all-scopes view exists + `scopes=["devDependencies"]` → `viewExists: false`.
- (c) `["b","a"]` matches a view synced `["a","b"]`; `["A","b"]` does **not** match `["a","b"]`.
- (d) Deleted view directory with a live cache entry → `viewExists: false`.
- (e) A check leaves the cache unpopulated.
- (f) A newer on-disk generation beats an older cached view for the same scope selection (global-by-recency across layers; same rule for scoped and empty-scope lookups).
- (g) Multiple same-scope on-disk generations → greatest parsed timestamp wins; equal timestamps → lexicographically greater `sessionId` wins deterministically.

## Requirement 3 — Scope-Aware Check Result Rendering

- The result SHALL render `viewExists`, `fresh`, `age`, `depHash`, `currentDepHash`, `dependencyCount`, a new `scopes` field, plus `failedDependencies:`/`error:` blocks when present.
- `scopes` renders the matched view's stored scopes sorted and comma-joined, `(all)` for an unscoped view, `N/A` when no view matched.
- `fresh` iff stored `depHash == currentDepHash`. If the hash cannot be computed, `currentDepHash` renders empty and view fields render `N/A`/false (not an error).
- Execution failures return `isError=true` with path-free messages (invariant #24).
- **Cancellation contract (invariant #25):** a `CancellationException` originating during service-side hash computation reaches the caller unchanged — the service rethrows it before mapping failures (it MUST NOT become the empty-hash non-error result), and the tool rethrows `CancellationException` before its generic catch as a boundary guard. Ordinary hash failures remain the specified non-error empty-hash result.
- Multiple scopes combine as a union/set identity for view selection; OR applies to dependency inclusion at sync time — both documented.
- **Stated deviation:** view selection does NOT use the `endsWith(":$userScope")` predicate. That predicate selects dependencies INTO a view at sync time; view selection is by exact scope-set identity, keyed on `ViewCacheKey`/`ViewManifest.scopes`.

## Service & Tool Changes (architecture)

- **Service signature unchanged:** `suspend fun check(projectRoot: Path, scopes: Set<String> = emptySet()): StalenessCheck`.
- **`StalenessCheck`** gains `scopes: Set<String> = emptySet()` (default keeps existing call sites compiling).
- **`SyncCheckTools`** implements the tool; uses a shared `validateProjectRoot` helper extracted from `ReadSourcesTools` (no behavior change, exact ordered messages), rethrows `CancellationException` before the generic catch, and renders the `scopes` line with `(all)`/`N/A` conventions.
- **Docs/skill:** run `:updateToolsList` (currently a placeholder no-op but mandated); update `docs/tools/two-tool-workflow.md`; extend `src/main/skills/read-dependency-sources/SKILL.md` with a scoped freshness-check section.
