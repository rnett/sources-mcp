package dev.rnett.sources.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.exists

/**
 * Owns the paired in-memory view cache and the per-key sync-mutex registry (Invariants #16/#22/#23/#30).
 *
 * Cache keys are scope-keyed `ViewCacheKey(projectRoot, scopes)` (Invariant #16), so views for the same
 * project synced with different scope selections coexist without evicting or shadowing each other.
 *
 * The view cache and the sync-mutex registry are mutated only through the single paired-eviction API
 * [evictBothCaches] (Invariant #23): a view entry is always removed together with the registry's
 * idle-only holder rule — the holder is removed only when it has no registered callers and is unlocked
 * (Invariant #22). In-flight holders are retained until the last registered caller departs via
 * [withPerViewMutex] cleanup. No code path removes a view entry without applying this rule, and no
 * eviction path removes a view directory or manifest from disk (evicted views remain discoverable
 * through the on-disk scan used by the staleness check).
 */
class ViewCacheManager(
    private val viewCacheMaxEntries: Int = MAX_CACHE_SIZE,
    internal var capacityEvictionVictimSelectorForTest: ((Set<ViewCacheKey>, Int) -> List<ViewCacheKey>)? = null,
) {
    private val logger = LoggerFactory.getLogger(ViewCacheManager::class.java)

    private class SyncMutexEntry(
        val mutex: Mutex = Mutex(),
        var users: Int = 0,
    )

    private val viewCache = ConcurrentHashMap<ViewCacheKey, SessionView>()
    private val syncMutexes = ConcurrentHashMap<ViewCacheKey, SyncMutexEntry>()

    init {
        require(viewCacheMaxEntries > 0) { "viewCacheMaxEntries must be positive" }
    }

    companion object {
        private const val MAX_CACHE_SIZE = 100
    }

    private fun SessionView.isValid(): Boolean = baseDir.exists() && sourcesDir.exists()

    /**
     * Returns the cached view for [key] if present and valid (its directories still exist), evicting a
     * stale entry (via [evictBothCaches]) and returning `null` otherwise.
     */
    fun getValidCachedView(key: ViewCacheKey): SessionView? {
        val view = viewCache[key] ?: return null
        if (view.isValid()) return view
        evictBothCaches(key)
        logger.warn("Evicted stale cache entry for view ${view.sessionId} - directory no longer exists")
        return null
    }

    /** Stores [view] under [key] and applies capacity eviction if the cache exceeds its bound. */
    fun putView(key: ViewCacheKey, view: SessionView) {
        viewCache[key] = view
        evictCacheIfNecessary()
    }

    /** Returns the cached [SessionView] for [projectRoot]/[scopes], or `null` if none is valid. */
    fun getView(projectRoot: Path, scopes: Set<String> = emptySet()): SessionView? {
        val cacheKey = ViewCacheKey.create(projectRoot, scopes)
        return getValidCachedView(cacheKey)
    }

    /** Removes the in-memory entry (paired idle-only registry rule) for [projectRoot]/[scopes]; disk is untouched. */
    fun evictView(projectRoot: Path, scopes: Set<String> = emptySet()) {
        val cacheKey = ViewCacheKey.create(projectRoot, scopes)
        evictBothCaches(cacheKey)
    }

    internal fun keysSnapshot(): Set<ViewCacheKey> = viewCache.keys.toSet()

    internal fun cacheEntriesSnapshot(): Set<Map.Entry<ViewCacheKey, SessionView>> = viewCache.entries.toSet()

    internal fun syncMutexKeysSnapshot(): Set<ViewCacheKey> = syncMutexes.keys.toSet()

    internal fun syncMutexUsersForTest(key: ViewCacheKey): Int? {
        var users: Int? = null
        syncMutexes.computeIfPresent(key) { _, entry ->
            users = entry.users
            entry
        }
        return users
    }

    internal fun installIdleSyncMutexHolderForTest(key: ViewCacheKey) {
        require(viewCache.containsKey(key)) { "An idle holder requires an existing view-cache key" }
        syncMutexes.compute(key) { _, existing ->
            require(existing == null) { "A sync-mutex holder already exists for the key" }
            SyncMutexEntry()
        }
    }

    /**
     * Runs [block] under the per-key mutex for [key], registering the caller on entry and
     * deregistering on every exit path (success, failure, or cancellation). Only the last departing
     * caller removes the holder (Invariant #22 ownership-limited removal).
     */
    suspend fun <T> withPerViewMutex(key: ViewCacheKey, block: suspend () -> T): T {
        val entry = syncMutexes.compute(key) { _, existing ->
            (existing ?: SyncMutexEntry()).also { it.users++ }
        }!!
        return try {
            entry.mutex.withLock {
                block()
            }
        } finally {
            syncMutexes.compute(key) { _, existing ->
                if (existing == null) {
                    null
                } else {
                    existing.users--
                    if (existing.users == 0) null else existing
                }
            }
        }
    }

    /**
     * Single paired-eviction API (Invariant #23): atomically removes the `viewCache` entry and, if the
     * per-key sync mutex is idle (no registered callers and unlocked), removes the registry holder too.
     * In-flight holders are retained until the last registered caller departs (Invariant #22).
     */
    fun evictBothCaches(key: ViewCacheKey) {
        viewCache.remove(key)
        syncMutexes.computeIfPresent(key) { _, entry ->
            if (entry.users == 0) null else entry
        }
    }

    /**
     * Immediately trims [viewCache] to [viewCacheMaxEntries]. Each evicted key goes through the paired
     * [evictBothCaches] API, preserving the idle-only holder rule for in-flight callers.
     */
    internal fun evictCacheIfNecessary() {
        if (viewCache.size <= viewCacheMaxEntries) return

        val excess = viewCache.size - viewCacheMaxEntries
        val snapshot = viewCache.keys.toSet()
        val keysToEvict = capacityEvictionVictimSelectorForTest?.invoke(snapshot, excess)?.also { selected ->
            require(selected.size == excess) { "Capacity victim selector must return exactly $excess keys" }
            require(selected.toSet().size == selected.size) { "Capacity victim selector returned duplicate keys" }
            require(selected.all(snapshot::contains)) { "Capacity victim selector returned an unknown key" }
        } ?: viewCache.keys.take(excess)

        for (key in keysToEvict) {
            evictBothCaches(key)
        }
    }
}
