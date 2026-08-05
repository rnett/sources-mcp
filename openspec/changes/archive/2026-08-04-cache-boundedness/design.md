# Design: Cache Boundedness

## Scope & Design Intent

Roadmap Phase 4 item 1 (Invariant #30) requires every in-memory cache keyed by user-provided inputs to have a bounded maximum size or TTL-based eviction because unbounded growth in the long-running server is a memory leak. The accurate current state (the roadmap text is stale): `SourcesViewService.viewCache` IS bounded at `MAX_CACHE_SIZE = 100`; its only insert (the successful sync path) is immediately followed by `evictCacheIfNecessary()`, which trims to the cap. `SourcesViewService.syncMutexes` is a transient keyed-mutex registry rather than a cache, but its current lifecycle is unsafe. Each call that passes the early cache-hit check obtains a mutex through `computeIfAbsent` at line 98 and unconditionally removes the key in `finally` at lines 183-185. With overlapping same-key callers, the first departure can remove the shared mutex while another caller still holds or waits for it, so a late caller can create a replacement mutex and violate per-key serialization. Calls that return early on a still-valid cached view at line 95 do so before registration and neither register nor remove an entry they never owned. The corrected registry is reference-counted: entries exist exactly for keys with at least one registered-but-not-departed caller, so its size is at most the number of concurrently active keys and it cannot accumulate entries across quiescent periods. View-cache and registry sizes are generally unequal (for example, 100 cached views and an empty registry). `DedupCache` is already a bounded, access-ordered, thread-safe LRU (`BoundedLruCache`). The residual Invariant #30 cache gap is `DependencyAnalyzer.managedFilesCache` (`DependencyAnalyzer.kt:107`), a plain `mutableMapOf<Path, Pair<Long, Analyzer.ManagedFileInfo>>` with a 60-second TTL but no size bound and no synchronization. Secondary gaps are missing tests for view-cache boundedness and registry lifecycle, and the absence of Invariant #30 from `openspec/specs/dependency-analysis/spec.md`.

Hash semantics: the dependency hash digests manager ids, file paths, and CURRENT bytes of the resolved managed-file set. Discovery state determines WHICH files participate; file contents are always read fresh at hash time.

Non-goals (explicitly out of scope):
- No modification of `DedupCache`/`BoundedLruCache`; it is already bounded and thread-safe, and is reused unchanged.
- No change to `FileLockManager.registry` (a lock registry with explicit removal, not a cache), `DependencyCacheService` (disk-backed, not in-memory), or function-local maps in `SourcesViewService`.
- No environment-variable configuration; caps are constructor parameters only.
- No tool-description or skills changes (no `:updateToolsList` needed).

## Capability Delta Target

`openspec/specs/dependency-analysis/spec.md` via `## ADDED Requirements` only. The two requirement names remain "Bounded Managed-File Resolution Cache" and "Bounded View Cache with Transient Sync-Mutex Registry". Nothing existing is MODIFIED, so no full-requirement rewrites are needed.

## Decision 1: Bound `managedFilesCache` with `BoundedLruCache`

`DependencyAnalyzer.managedFilesCache` is replaced by the existing thread-safe `BoundedLruCache` (access-ordered LRU), accessed only through `resolveManagedFilesCached`. That wrapper invokes the optional pre-lock test callback and delegates to an `@Synchronized` helper that owns the complete cache protocol. `DependencyAnalyzer` gains defaulted constructor parameters:

- `managedFilesCacheMaxEntries: Int = 100`
- `managedFilesTtl: kotlin.time.Duration = 60.seconds`
- `nanoTimeSource: () -> Long = System::nanoTime`

`resolveManagedFilesCached` implements get -> TTL-check -> invalidate -> `computeIfAbsent` (compute-under-lock): read the cached value; if within the TTL, return it; if expired, invalidate it; otherwise, `computeIfAbsent` re-resolves managed files under the lock. A within-TTL hit does not extend the TTL, which is measured from insertion. The outer synchronization boundary makes this multi-operation protocol atomic. It does not compensate for an unsafe cache: `BoundedLruCache` itself is thread-safe because all state-accessing methods are synchronized. Concurrent callers for the same root therefore serialize on a miss and share one computation. Test-only accessors expose observable state: `internal fun managedFilesCacheSize(): Long` exposes the size, and `internal fun managedFilesResolutionCount(): Long` returns a monotonically increasing count of managed-file resolutions actually performed, incremented exactly once per resolution executed under the outer lock (miss or TTL expiry).

T6 uses a named, null-default constructor seam, `managedFilesCacheTestGate: ManagedFilesCacheTestGate? = null`. `ManagedFilesCacheTestGate` provides `beforeProtocolLock(projectRoot: Path)`, invoked immediately before each no-supplied-managed-files caller attempts the synchronized cache protocol, and `afterMissBeforeResolution(projectRoot: Path)`, invoked by the miss winner while it holds the protocol lock, after absence or expiry is established but immediately before `findProjectManagedFiles`. The test blocks the winner in `afterMissBeforeResolution` until `beforeProtocolLock` has recorded all N attempts for the same cold root, then releases it. The gate is coordination-only: it cannot supply or replace a resolution, mutate the cache, bypass the lock, change counter increments, or run when null; the null production path adds no blocking or policy change. KDoc documents the boundedness (including `BoundedLruCache`'s silent clamp of caps above 100 to 100 and its `require(> 0)`), TTL, Invariant #30, atomic multi-operation protocol, test-gate constraints, and discovery-only caching contract: the cache holds which files belong to the project, never file contents. Contents are read fresh at hash time, so changes to already-discovered files are reflected immediately while new manifest files enter the hash only at the next discovery.

Rationale: reusing `BoundedLruCache` avoids a second, near-identical cache implementation and matches the existing bounded-cache pattern used by `DedupCache`. A plain `mutableMapOf` plus ad hoc eviction was rejected because it would duplicate LRU logic and still lack synchronization. An unbounded map with TTL only was rejected because TTL bounds staleness, not memory growth.

## Decision 2: Reference-Counted Sync-Mutex Registry

The registry value changes from `Mutex` to a holder such as `SyncMutexEntry { val mutex = Mutex(); var users = 0 }`. The `users` field is plain mutable state because every read and mutation occurs inside `ConcurrentHashMap.compute` for that key, under the map bin lock.

Registration replaces `computeIfAbsent` at `SourcesViewService.kt:98`:

```kotlin
val entry = syncMutexes.compute(cacheKey) { _, existing ->
    (existing ?: SyncMutexEntry()).also { it.users++ }
}!!
```

Every overlapping caller for a key receives the same entry. `users` counts callers that registered but have not yet departed. Serialization remains `entry.mutex.withLock { ... }`.

Deregistration replaces the unconditional `finally { syncMutexes.remove(cacheKey) }` at lines 183-185 and remains in the same position, after `withLock` has released the mutex:

```kotlin
syncMutexes.compute(cacheKey) { _, existing ->
    if (existing == null) {
        null
    } else {
        existing.users--
        if (existing.users == 0) null else existing
    }
}
```

Only the last departing registered caller removes the mapping, on every exit path (success, failure, or cancellation). Registration is atomic, so a late joiner obtains the existing entry while any caller holds or waits for its mutex. Deregistration occurs only after the departing caller releases the mutex and removes the entry only after observing zero registered users under `compute`. The replacement-mutex window therefore does not exist. Identity-conditional `remove(key, mutex)` is explicitly not used because the first finisher could still remove a shared mutex while another caller waits on it.

Safety: at most one sync critical section for a key executes at a time, including a third caller arriving while earlier callers execute or wait. Liveness: every registered caller decrements in `finally`, and the last departure removes the holder. Boundedness (Invariant #30): entries exist exactly for keys with one or more registered-but-not-departed callers, registry size is no greater than concurrently active keys, and nothing accumulates across quiescent periods. This satisfies Invariant #22 with ownership-limited removal.

## Decision 3: Injectable View-Cache Cap and Key-Set Observability

`SourcesViewService` gains a `viewCacheMaxEntries: Int = MAX_CACHE_SIZE` constructor parameter with `require(> 0)`. `evictCacheIfNecessary()` compares the cache size against it instead of the hard-coded constant. Test-only `internal` accessors expose defensive state:

- `internal fun viewCacheKeysSnapshot(): Set<ViewCacheKey>`
- `internal fun syncMutexKeysSnapshot(): Set<ViewCacheKey>`
- `internal fun syncMutexUsersForTest(key: ViewCacheKey): Int?`
- `internal fun installIdleSyncMutexHolderForTest(key: ViewCacheKey)`

`installIdleSyncMutexHolderForTest` requires an existing view-cache key, fails rather than replacing any registered holder, and creates only a zero-user holder. It exists solely to make the otherwise unreachable idle paired-removal branch observable; production code never calls it. The registered-user accessor is read-only and returns a snapshot from an atomic per-key map operation.

A second test-only seam, `internal var capacityEvictionVictimSelectorForTest: ((Set<ViewCacheKey>, Int) -> List<ViewCacheKey>)? = null`, receives a defensive snapshot of current view-cache keys and the exact excess count. When non-null, capacity eviction requires exactly that many distinct keys, all present in the snapshot, and fails on invalid output rather than silently changing the eviction count. When null, the existing approximate `viewCache.keys.take(excess)` selection remains unchanged. The hook selects victims only; it cannot change cap enforcement, view removal, idle-only registry cleanup, or any non-eviction path. The default values preserve current production behavior exactly, and existing call sites compile unchanged (Invariant #26).

## Decision 4: Eventual Paired Eviction with an In-Flight Exemption

The view cache's eviction order remains approximate (no strict LRU), and capacity eviction removes the selected view-cache entry immediately so the heavy structure keeps its hard cap. Tests use `capacityEvictionVictimSelectorForTest` to select a known existing holder deterministically; they do not depend on `ConcurrentHashMap` iteration order, and the null production path keeps the approximate policy unchanged. At `SourcesViewService.kt:672`, paired registry cleanup becomes an atomic `compute` that removes the holder only when `users == 0`; it retains holders with `users > 0`. The last registered caller later removes a retained holder through normal deregistration. For an evicted key, registry cleanup is therefore eventual: the retained holder is absent after the final registered caller departs. The key is also absent from the view cache only if no later in-flight sync has legitimately reinserted a view for that key. Capacity eviction may not remove a registry entry for a key with `users > 0`.

This in-flight exemption is the documented deviation required by Invariant #32. Mid-flight, `syncMutexKeysSnapshot() subsetOf viewCacheKeysSnapshot()` is not a valid invariant because an evicted in-flight key may legitimately remain in the registry while absent from the view cache. Tests instead force a known victim and observe its lifecycle: an evicted idle holder is absent from both structures; an evicted in-flight holder remains only in the registry until an in-flight sync may legitimately reinsert a fresh view; and after all registered callers depart, the retained registry holder is absent regardless of whether such a reinsertion occurred. View-cache absence after final departure is required only when no later in-flight sync reinserted the key. The view-cache size never exceeds the cap.

`evictView` (lines 581-584) and stale-view removal (lines 654-660) remain view-cache-only. They cannot strand a holder because registered callers own deregistration. Refresh-mode removal likewise changes only the view cache. No removal path deletes on-disk views or manifests.

## Decision 5: Spec Delta Shape

Two ADDED requirements in the `dependency-analysis` capability, one per bounded cache:

- "Bounded Managed-File Resolution Cache": bounded, access-ordered LRU; thread-safe; keyed by project root; TTL default 60 seconds measured from insertion (hits do not extend it); max 100 entries by default (clamped at 100); correctness-safe eviction and expiry; discovery-only caching with immediate content-change detection; and one shared resolution for concurrent same-root misses. It has 6 scenarios.
- "Bounded View Cache with Transient Sync-Mutex Registry": view-cache cap (default 100); a reference-counted holder registry with one shared mutex for all overlapping same-key callers; ownership-limited cleanup; eventual paired eviction with an in-flight exemption; transient boundedness; and preservation of on-disk views. It has 6 scenarios.

## Verification Plan

### DependencyAnalyzerTest (injected cap/TTL/clock/gate; Power Assert; no sleeps)

- **T1: Size bound enforced.** Cap = 3; hash 5 distinct roots; cache size stays <= 3 via `managedFilesCacheSize()`.
- **T2: Eviction transparent.** Cap = 1; hash A, hash B (evicts A), then hash A again; the result equals the first hash for unchanged files.
- **T3: Within-TTL reuse.** Add a second manifest file; the hash remains unchanged within the TTL.
- **T4: TTL expiry rediscovery.** Advance the injected clock past the TTL; the hash changes and reflects the new manifest file.
- **T5: Content change immediate.** Modify an already-discovered file within the TTL; the hash changes immediately.
- **T6: Concurrent misses share exactly one resolution.** Use a real parallel execution context (`runBlocking` with `launch(Dispatchers.Default)` or an explicit thread pool) and `ManagedFilesCacheTestGate`. Capture `managedFilesResolutionCount()` before the burst. Hold the first caller in `afterMissBeforeResolution` after it establishes the cold miss while still holding the protocol lock; wait until `beforeProtocolLock` proves all N callers have attempted that same root; then release the first resolution. After completion, all hashes agree and the counter delta is exactly 1. The test must fail for an implementation that allows more than one resolution for that burst. Use synchronization gates, not sleeps.

### SourcesViewServiceTest (mockk analyzer/downloader; distinct keys via distinct scopes on the same temp directory)

- **V1: Cap plus deterministic paired-eviction branches.** Cap = 3. For the in-flight branch, sync K1-K3 to completion, start a `SyncMode.REDOWNLOAD_SOURCES` re-sync of K1, and hold K1 in a mocked collaborator with `syncMutexUsersForTest(K1) == 1`. Configure `capacityEvictionVictimSelectorForTest` to select K1, then complete fresh K4 to trigger capacity eviction. Assert K1 is absent from the view cache but still has `users == 1` in the registry, and the view-cache size never exceeds 3. This exact assertion must fail if capacity eviction unconditionally removes the known in-flight holder. Release K1 and assert it then leaves the registry. Do not require K1 to remain absent from the view cache after release because the resumed re-sync may legitimately insert a fresh K1 view; require final view-cache absence only if the fixture prevents any later in-flight reinsertion. For the idle branch, use a fresh fixture with K1-K3 cached, call `installIdleSyncMutexHolderForTest(K1)`, force K1 as the known victim when K4 triggers eviction, and assert K1 is removed from both structures. This exact assertion must fail if paired idle-holder removal is omitted. Both branches select only the victim under test and do not assert production eviction order.
- **V2: Registry empty after successes.** After successful syncs complete, `syncMutexKeysSnapshot()` is empty.
- **V3: Failed syncs do not accumulate.** Stub `analyzeDependencies` to throw for 4 keys; after each call and after all calls, both snapshots are empty.
- **V4: Stale removal retains nothing.** Delete a cached view's `baseDir`, then re-sync; a fresh view replaces the stale one and the registry is empty. Cover the `check()` dead-entry path as well.
- **V5: Disk preservation and discoverability.** Evicted views' `baseDir` and `manifest.json` remain on disk, and `check()` still reports them.
- **V6: Overlapping same-key callers keep one mutex, including across eviction.** Use a real parallel execution context, deterministic gates, `syncMutexUsersForTest`, and an occupancy gauge at the mocked critical collaborator. In the primary race, A, B, and C must all use `SyncMode.REDOWNLOAD_SOURCES` or an equivalent existing fixture arrangement that bypasses both the early cache-hit return and the inner post-mutex cached-view recheck, so every participant necessarily reaches the measured collaborator. A enters and remains gated with occupancy 1. Start B, prove `users == 2` while A remains gated, and prove B has not entered the collaborator. Release A; when B acquires the mutex, hold it at a pre-entry collaborator gate that does not increment occupancy. Await A's completion, which proves A released the mutex and completed deregistration. Release B past the pre-entry gate so it enters measured occupancy and remains gated; only then start C. Assert C cannot enter while B is held and `maxConcurrent == 1`; release B and complete all callers. The test must reach `maxConcurrent == 2` against the current `computeIfAbsent` plus unconditional-removal behavior because A's completed deregistration deletes B's holder before C registers, allowing C to install a replacement mutex while B is held. Repeat as an eviction-interaction variant with a cap of 1: hold a `REDOWNLOAD_SOURCES` K1 re-sync in flight, configure `capacityEvictionVictimSelectorForTest` to select that known K1 when K2 completes, assert K1 is absent from the view cache but still registered with the same user count, then start another K1 caller and prove it queues on the retained holder. This variant must fail if capacity eviction removes the known in-flight holder. After release and completion, assert K1 is absent from the registry; assert view-cache absence only if no later in-flight K1 sync reinserted a fresh view. No sleeps.

## Risks / Trade-offs

- [Serialized re-resolution under the outer lock on cache miss] -> compute-under-lock occurs only on a miss or TTL expiry, and concurrent same-root callers share one computation.
- [The cache protocol spans multiple individually thread-safe operations] -> the outer `@Synchronized` boundary makes get, TTL check, invalidation, and `computeIfAbsent` atomic as one protocol; `BoundedLruCache` itself is already thread-safe.
- [A tiny holder may outlive its evicted view entry] -> only while `users > 0`; the last registered caller removes it, so registry size remains bounded by active keys and eventual registry cleanup is guaranteed. A later in-flight sync may legitimately reinsert the view after capacity eviction, so final view-cache absence is guaranteed only when no such reinsertion occurs.
- [TTL semantics depend on a clock] -> `nanoTimeSource` defaults to `System::nanoTime` and is injectable for deterministic tests.
- [Approximate view-cache eviction could evict a recently used entry] -> this is the documented status quo; correctness is preserved because eviction removes in-memory state only and evicted views remain discoverable through the on-disk scan.

## Service & Test Changes (Architecture)

- **`DependencyAnalyzer.kt`:** replace `managedFilesCache` with `BoundedLruCache`; add three defaulted constructor parameters and the null-default `ManagedFilesCacheTestGate`; preserve TTL and compute-under-lock semantics in `resolveManagedFilesCached`; add `managedFilesCacheSize()` and `managedFilesResolutionCount()` observability; document boundedness, TTL, atomic protocol, gate constraints, and discovery-only caching.
- **`SourcesViewService.kt`:** add the `SyncMutexEntry` holder and reference-counted registry; replace registration at line 98; replace deregistration at lines 183-185; make capacity eviction at line 672 idle-only; leave `evictView` and stale removal view-cache-only; add `viewCacheMaxEntries`, defensive snapshots, `syncMutexUsersForTest`, `installIdleSyncMutexHolderForTest`, and the null-default `capacityEvictionVictimSelectorForTest` with the constraints above.
- **Tests:** `DependencyAnalyzerTest` T1-T6 and `SourcesViewServiceTest` V1-V6 exactly as specified above. Use Power Assert, real parallel execution for T6/V6, deterministic barriers and test seams, and no sleeps.
- **Verification:** run `./gradlew test integrationTest` during implementation, then `openspec validate 2026-08-04-cache-boundedness --strict`. Do not run `:updateToolsList`, `openspec sync`, or `openspec archive` for this change.
