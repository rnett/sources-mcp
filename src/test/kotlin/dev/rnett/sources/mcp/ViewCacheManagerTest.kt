package dev.rnett.sources.mcp

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ViewCacheManagerTest {

    @TempDir
    lateinit var tempDir: Path

    private fun makeView(sessionId: String, scopes: Set<String> = emptySet()): SessionView {
        val key = ViewCacheKey.create(tempDir.resolve("project").also { it.createDirectories() }, scopes)
        val baseDir = tempDir.resolve("views").resolve(sessionId)
        baseDir.createDirectories()
        val sourcesDir = baseDir.resolve("sources").also { it.createDirectories() }
        val manifest = ViewManifest(
            sessionId = sessionId,
            timestamp = "2026-01-01T00:00:00Z",
            projectRoot = key.normalizedProjectRoot.toString(),
            scopes = scopes,
            depHash = "hash-$sessionId",
            dependencies = emptyList(),
        )
        return SessionView(sessionId, baseDir, sourcesDir, manifest)
    }

    private fun projectDir(): Path = tempDir.resolve("project").also { it.createDirectories() }

    @Test
    fun testViewsWithDifferentScopesCoexistInCache() {
        val cache = ViewCacheManager()
        val root = projectDir()
        val keyA = ViewCacheKey.create(root, setOf("compile"))
        val keyB = ViewCacheKey.create(root, setOf("test"))

        cache.putView(keyA, makeView("session-a", setOf("compile")))
        cache.putView(keyB, makeView("session-b", setOf("test")))

        assertTrue(cache.keysSnapshot().contains(keyA), "Scope-keyed view A should be cached")
        assertTrue(cache.keysSnapshot().contains(keyB), "Scope-keyed view B should be cached")
        assertEquals(2, cache.keysSnapshot().size, "Both scope-keyed views must coexist")
        assertEquals("session-a", cache.getView(root, setOf("compile"))?.sessionId)
        assertEquals("session-b", cache.getView(root, setOf("test"))?.sessionId)
    }

    @Test
    fun testCacheRejectsCapacityExcess() {
        val cache = ViewCacheManager(viewCacheMaxEntries = 2)
        val root = projectDir()
        val keyA = ViewCacheKey.create(root, setOf("a"))
        val keyB = ViewCacheKey.create(root, setOf("b"))
        val keyC = ViewCacheKey.create(root, setOf("c"))

        cache.putView(keyA, makeView("a"))
        cache.putView(keyB, makeView("b"))
        cache.putView(keyC, makeView("c"))

        assertTrue(cache.keysSnapshot().size <= 2, "Cache must be bounded to configured max entries")
        assertEquals(2, cache.keysSnapshot().size)
    }

    @Test
    fun testEvictBothCachesRemovesViewAndIdleMutexHolderAtomically() {
        val cache = ViewCacheManager()
        val root = projectDir()
        val key = ViewCacheKey.create(root, setOf("compile"))
        cache.putView(key, makeView("session"))
        cache.installIdleSyncMutexHolderForTest(key)

        assertTrue(cache.syncMutexKeysSnapshot().contains(key), "Precondition: idle holder installed")

        cache.evictBothCaches(key)

        assertFalse(cache.keysSnapshot().contains(key), "View entry must be evicted")
        assertFalse(cache.syncMutexKeysSnapshot().contains(key), "Idle sync-mutex holder must be evicted in the same call")
    }

    @Test
    fun testPerViewMutexHolderRemovedAfterCriticalSection() = runTest {
        val cache = ViewCacheManager()
        val root = projectDir()
        val key = ViewCacheKey.create(root, setOf("compile"))
        cache.putView(key, makeView("session"))

        assertTrue(cache.syncMutexKeysSnapshot().isEmpty(), "Precondition: no holder before critical section")

        cache.withPerViewMutex(key) {
            assertEquals(1, cache.syncMutexUsersForTest(key), "One registered caller while inside the critical section")
            assertTrue(cache.syncMutexKeysSnapshot().contains(key))
        }

        assertNull(cache.syncMutexUsersForTest(key), "Holder must be removed after the last caller departs")
        assertTrue(cache.syncMutexKeysSnapshot().isEmpty(), "Sync-mutex registry must be empty after cleanup")
    }

    @Test
    fun testCapacityEvictionHonorsInjectableVictimSelector() {
        val cache = ViewCacheManager(viewCacheMaxEntries = 2)
        cache.capacityEvictionVictimSelectorForTest = { snapshot, excess ->
            snapshot.filter { it.scopes == setOf("a") }.take(excess)
        }
        val root = projectDir()
        val keyA = ViewCacheKey.create(root, setOf("a"))
        val keyB = ViewCacheKey.create(root, setOf("b"))
        val keyC = ViewCacheKey.create(root, setOf("c"))

        cache.putView(keyA, makeView("a"))
        cache.putView(keyB, makeView("b"))
        cache.putView(keyC, makeView("c"))

        assertFalse(cache.keysSnapshot().contains(keyA), "Victim selector chose key A to evict")
        assertTrue(cache.keysSnapshot().contains(keyB))
        assertTrue(cache.keysSnapshot().contains(keyC))
    }

    @Test
    fun testGetValidCachedViewEvictsStaleEntryWhenDirectoriesRemoved() {
        val cache = ViewCacheManager()
        val root = projectDir()
        val key = ViewCacheKey.create(root, setOf("compile"))
        cache.putView(key, makeView("session"))
        assertNotNull(cache.getValidCachedView(key))

        // Remove the underlying view directory so the cache entry becomes stale.
        tempDir.resolve("views").resolve("session").toFile().deleteRecursively()

        assertNull(cache.getValidCachedView(key), "Stale entry must be evicted")
        assertTrue(cache.keysSnapshot().isEmpty(), "Stale entry must leave the cache")
    }
}
