package dev.rnett.sources.mcp

import java.util.LinkedHashMap

/**
 * Thread-safe, bounded, access-ordered LRU cache with configurable maximum size.
 *
 * Uses a synchronized [LinkedHashMap] with [accessOrder]=true and
 * [removeEldestEntry] to enforce eviction. The default maximum size is 100 entries;
 * values exceeding this are silently clamped to 100.
 *
 * This cache is in-memory only — it self-invalidates naturally because CAS keys change when
 * content changes. No persistent storage is used.
 *
 * @param maxMaxEntries Maximum number of entries (default 100, clamped). Values >100 are silently clamped.
 */
class BoundedLruCache<K : Any, V : Any>(
    private val maxMaxEntries: Int = 100,
) {
    private val _map = LinkedHashMap<K, V>(16, 0.75f, true)
    private val maxEntries: Int = if (maxMaxEntries > 100) 100 else maxMaxEntries

    /**
     * Returns the value associated with [key], computing and storing it via [valueIfAbsent] if absent.
     * The entire operation is synchronized so concurrent callers compute a missing key at most once.
     */
    @Synchronized
    fun computeIfAbsent(key: K, valueIfAbsent: () -> V): V {
        val existing = _map[key]
        if (existing != null) {
            return existing
        }

        val newValue = valueIfAbsent()
        _map[key] = newValue
        evictIfNecessary()
        return newValue
    }

    private fun evictIfNecessary() {
        while (_map.size > maxEntries) {
            val eldest = _map.keys.iterator().next()
            _map.remove(eldest)
        }
    }

    /**
     * Returns the current number of entries in the cache.
     */
    @Synchronized
    fun size(): Long = _map.size.toLong()

    /**
     * Invalidates and removes the entry for [key], if present.
     */
    @Synchronized
    fun invalidate(key: K) {
        _map.remove(key)
    }

    /**
     * Returns the value for [key] and refreshes its access order.
     */
    @Synchronized
    operator fun get(key: K): V? = _map[key]

    /**
     * Returns the value for [key] and refreshes its access order.
     */
    @Synchronized
    fun touchAndGetValue(key: K): V? = _map[key]

    /**
     * Puts a value directly into the cache (used for pre-computed results).
     */
    @Synchronized
    fun put(key: K, value: V) {
        _map[key] = value
        evictIfNecessary()
    }

    /**
     * Clears all entries from the cache.
     */
    @Synchronized
    fun clear() {
        _map.clear()
    }

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    override fun toString(): String {
        val s = size()
        return "BoundedLruCache(size=$s, max=$maxEntries)"
    }
}
