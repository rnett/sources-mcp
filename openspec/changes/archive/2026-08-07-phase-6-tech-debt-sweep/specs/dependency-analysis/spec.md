## MODIFIED Requirements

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
