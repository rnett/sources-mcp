## ADDED Requirements

### Requirement: Bounded Managed-File Resolution Cache

The `DependencyAnalyzer` SHALL cache ORT managed-file resolution results in a process-local, bounded, access-ordered (LRU), thread-safe in-memory cache keyed by project root, with an accompanying time-to-live (default 60 seconds). The cache SHALL hold at most a configured maximum number of entries (default 100, configurable via constructor parameter; the underlying cache clamps caps above 100 to 100) and SHALL evict least-recently-used entries when the maximum is exceeded, so memory growth stays bounded regardless of how many distinct project roots are checked during the server's lifetime (Invariant #30). Eviction and TTL expiry are correctness-safe: a missing entry is transparently re-resolved on next use. The TTL caches discovery only, meaning which files belong to the project, and never file contents. Dependency hashes are always computed from the current bytes of the files in the discovered set at hash time, so changes to already-discovered files are reflected in the hash immediately, while newly added package-manager manifest files enter the hash only at the next discovery (TTL expiry or eviction). The TTL is measured from entry insertion; a cache hit within the TTL does not extend it. If concurrent callers request the same project root while its entry is missing or expired, the callers SHALL serialize on the atomic cache-resolution protocol and the underlying managed-file resolution SHALL execute at most once per miss, with subsequent callers reusing the computed entry.

#### Scenario: Size bound is enforced
- **WHEN** managed-file resolutions are requested for more distinct project roots than the configured maximum
- **THEN** least-recently-used entries are evicted and the cache size never exceeds the configured maximum

#### Scenario: Eviction is transparent
- **WHEN** a project root's cache entry was evicted and its dependency hash is requested again
- **THEN** the analyzer re-resolves managed files and returns the same hash as before eviction for unchanged files

#### Scenario: TTL expiry triggers rediscovery
- **WHEN** a cached entry is older than the TTL and the project gained a new package-manager manifest file since caching
- **THEN** the next dependency-hash computation rediscovers managed files and the hash reflects the new manifest file

#### Scenario: Within TTL the cached discovery is reused
- **WHEN** a cached entry is within the TTL and the project gained a new manifest file since caching
- **THEN** the cached managed-file set is reused and the hash does not yet reflect the new manifest file

#### Scenario: Content changes to discovered files are immediate
- **WHEN** a cached entry is within the TTL and the contents of an already-discovered file change
- **THEN** the next dependency-hash computation reflects the new contents immediately, without waiting for TTL expiry

#### Scenario: Concurrent misses share one resolution
- **WHEN** the first of N parallel dependency-hash requests establishes a missing or expired entry and resolution is held until every request has attempted the same project root
- **THEN** releasing resolution lets all requests return the same hash and the managed-file resolution executes exactly once for the whole burst

### Requirement: Bounded View Cache with Transient Sync-Mutex Registry

The `SourcesViewService` in-memory view cache SHALL hold at most a configured maximum number of entries (default 100, configurable via constructor parameter). The per-key sync-mutex registry SHALL store a reference-counted holder for each key with registered callers. Registration SHALL atomically create or reuse the holder and increment its caller count, so every overlapping caller for one key uses the same mutex. Each registered caller SHALL decrement the count after releasing that mutex on every exit path (success, failure, or cancellation), and only the last departing caller SHALL remove the mapping (Invariant #22 ownership-limited removal). A sync call that returns early on a still-valid cached view does so before registration and neither registers nor removes an entry it never owned. Registry entries therefore exist exactly for keys with at least one registered-but-not-departed caller; registry size is bounded by concurrently active keys and nothing accumulates across quiescent periods (Invariant #30).

When a successful sync insertion exceeds the maximum, capacity eviction SHALL remove excess view-cache entries immediately. It SHALL remove a corresponding registry holder only if the holder is idle, and MUST NOT remove a holder with registered callers. Registry cleanup under Invariant #23 is eventual for this documented in-flight exemption (Invariant #32): an evicted in-flight key may remain temporarily in the registry, but its retained holder SHALL be absent after its last registered caller departs. The key SHALL also be absent from the view cache only if no later in-flight sync has legitimately reinserted a view for that key. Explicit eviction, refresh-mode removal, and stale-view removal remain view-cache-only and rely on registered callers to perform holder cleanup. No removal path may delete view directories or manifests from disk; evicted views remain discoverable through the on-disk scan used by `check()` and view selection.

#### Scenario: View cache size bound is enforced
- **WHEN** syncs for more distinct (projectRoot, scopes) keys succeed than the configured maximum
- **THEN** the in-memory view cache size never exceeds the maximum

#### Scenario: Capacity eviction preserves in-flight serialization and eventually pairs removal
- **WHEN** a size-bound eviction is deterministically arranged to select a known view-cache key whose registry holder is idle or has registered callers
- **THEN** that exact idle holder is removed with the view entry, that exact in-flight holder remains available to all overlapping same-key callers, and the retained holder is absent after its last registered caller departs; the key is also absent from the view cache only if no later in-flight sync has reinserted a view, without changing or asserting the production eviction order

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
