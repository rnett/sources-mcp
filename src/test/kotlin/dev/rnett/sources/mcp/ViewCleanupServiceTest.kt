package dev.rnett.sources.mcp

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class ViewCleanupServiceTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun testOldViewsAreDeleted() {
        val env = SourcesMcpEnvironment(tempDir)
        val viewsDir = env.viewsDir
        val service = ViewCleanupService(env, maxAge = Duration.ofSeconds(1))

        val viewDir = viewsDir.resolve("old-view")
        viewDir.createDirectories()
        val oldTimestamp = Instant.now().minusSeconds(7200)
        viewDir.resolve("manifest.json").writeText("""{"sessionId": "test", "timestamp": "$oldTimestamp", "projectRoot": "/tmp", "scopes": [], "depHash": "abc", "dependencies": []}""")

        service.cleanup()

        assertFalse(viewDir.exists())
    }

    @Test
    fun testNewViewsAreNotDeleted() {
        val env = SourcesMcpEnvironment(tempDir)
        val viewsDir = env.viewsDir
        val service = ViewCleanupService(env, maxAge = Duration.ofMinutes(5))

        val viewDir = viewsDir.resolve("new-view")
        viewDir.createDirectories()
        viewDir.resolve("manifest.json").writeText("""{"sessionId": "test", "timestamp": "${Instant.now()}", "projectRoot": "/tmp", "scopes": [], "depHash": "abc", "dependencies": []}""")

        service.cleanup()

        assertTrue(viewDir.exists())
    }

    @Test
    fun testCleanupWithNoViewsDirectory() {
        val env = SourcesMcpEnvironment(tempDir)
        val viewsDir = env.viewsDir
        viewsDir.deleteRecursively()

        val service = ViewCleanupService(env, maxAge = Duration.ofSeconds(1))
        service.cleanup()

        // Verify cleanup does NOT recreate the views directory
        assertFalse(viewsDir.exists(), "cleanup should not recreate deleted views directory")
    }

    @Test
    fun testCleanupWithInvalidManifest() {
        val env = SourcesMcpEnvironment(tempDir)
        val viewsDir = env.viewsDir
        val service = ViewCleanupService(env, maxAge = Duration.ofSeconds(10))

        val viewDir = viewsDir.resolve("invalid-view")
        viewDir.createDirectories()
        viewDir.resolve("manifest.json").writeText("not valid json")

        service.cleanup()

        assertTrue(viewDir.exists())
    }

    @Test
    fun testCleanupWithDeletionFailure() {
        val env = SourcesMcpEnvironment(tempDir)
        val viewsDir = env.viewsDir
        val service = ViewCleanupService(env, maxAge = Duration.ofSeconds(1))

        val viewDir = viewsDir.resolve("locked-view")
        viewDir.createDirectories()
        val oldTimestamp = Instant.now().minusSeconds(7200)
        viewDir.resolve("manifest.json").writeText("""{"sessionId": "test", "timestamp": "$oldTimestamp", "projectRoot": "/tmp", "scopes": [], "depHash": "abc", "dependencies": []}""")
        val lockedFile = viewDir.resolve("locked-file")
        lockedFile.writeText("test")
        val raf = RandomAccessFile(lockedFile.toFile(), "rw")

        try {
            service.cleanup()
            assertTrue(viewDir.exists())
        } finally {
            raf.close()
            viewDir.deleteRecursively()
        }
    }

    // --- start()/stop() lifecycle tests ---

    @Test
    fun testStartPerformsInitialCleanup() {
        val env = SourcesMcpEnvironment(tempDir)
        val viewsDir = env.viewsDir
        val service = ViewCleanupService(env, maxAge = Duration.ofSeconds(1))

        val viewDir = createExpiredView(viewsDir, "start-cleanup-view")

        service.start()
        try {
            assertTrue(waitUntil { !viewDir.exists() }, "start() should perform initial cleanup asynchronously")
        } finally {
            service.stop()
        }
    }

    @Test
    fun testPeriodicCleanupPrunesExpiredViews() {
        val env = SourcesMcpEnvironment(tempDir)
        val initialCleanup = CountDownLatch(1)
        val service = RecordingCleanupService(
            env = env,
            cleanupInterval = Duration.ofMillis(25),
            initialCleanup = initialCleanup,
        )

        service.start()
        try {
            assertTrue(initialCleanup.await(2, TimeUnit.SECONDS), "initial cleanup should complete")
            val viewDir = createExpiredView(env.viewsDir, "periodic-cleanup-view")

            assertTrue(waitUntil { !viewDir.exists() }, "periodic cleanup should prune an expired view")
            assertTrue(service.cleanupCalls.get() >= 2, "cleanup should run again after the initial scan")
        } finally {
            service.stop()
        }
    }

    @Test
    fun testCleanupSchedulerRecoversAfterInitialFailure() {
        val env = SourcesMcpEnvironment(tempDir)
        val secondCleanupCompleted = CountDownLatch(1)
        val service = FailingFirstCleanupService(
            env = env,
            cleanupInterval = Duration.ofMillis(25),
            secondCleanupCompleted = secondCleanupCompleted,
        )
        val viewDir = createExpiredView(env.viewsDir, "recovery-cleanup-view")

        service.start()
        try {
            assertTrue(secondCleanupCompleted.await(2, TimeUnit.SECONDS), "cleanup should retry after the initial scan fails")
            assertFalse(viewDir.exists(), "the retry should prune the expired view")
            assertTrue(service.cleanupCalls.get() >= 2, "cleanup should run at least twice")
        } finally {
            service.stop()
        }
    }
    @Test
    fun testStopPreventsPeriodicCleanup() {
        val env = SourcesMcpEnvironment(tempDir)
        val initialCleanup = CountDownLatch(1)
        val cleanupInterval = Duration.ofMillis(50)
        val service = RecordingCleanupService(
            env = env,
            cleanupInterval = cleanupInterval,
            initialCleanup = initialCleanup,
        )

        service.start()
        assertTrue(initialCleanup.await(2, TimeUnit.SECONDS), "initial cleanup should complete")
        service.stop()
        val callsAtStop = service.cleanupCalls.get()
        val viewDir = createExpiredView(env.viewsDir, "stopped-cleanup-view")

        Thread.sleep(cleanupInterval.toMillis() * 3)

        assertTrue(viewDir.exists(), "an expired view created after stop() must not be pruned")
        assertTrue(service.cleanupCalls.get() == callsAtStop, "stop() should prevent later cleanup calls")
    }

    @Test
    fun testStopIsNoOpOnUnstartedService() {
        val env = SourcesMcpEnvironment(tempDir)
        val service = ViewCleanupService(env, maxAge = Duration.ofHours(24))

        service.stop()
    }

    // --- readTimestamp fallback tests ---

    @Test
    fun testReadTimestampFallbackToLastModifiedWhenNoTimestampKey() {
        val env = SourcesMcpEnvironment(tempDir)
        val viewsDir = env.viewsDir
        val service = ViewCleanupService(env, maxAge = Duration.ofDays(365))

        val viewDir = viewsDir.resolve("no-timestamp-view")
        viewDir.createDirectories()
        viewDir.resolve("manifest.json").writeText("""{"sessionId": "test", "projectRoot": "/tmp"}""")

        service.cleanup()
        assertTrue(viewDir.exists(), "View with valid JSON but no timestamp key should not crash cleanup")
    }

    @Test
    fun testReadTimestampFallbackToLastModifiedWhenNoManifestFile() {
        val env = SourcesMcpEnvironment(tempDir)
        val viewsDir = env.viewsDir
        val service = ViewCleanupService(env, maxAge = Duration.ofDays(365))

        val viewDir = viewsDir.resolve("no-manifest-view")
        viewDir.createDirectories()

        service.cleanup()
        assertTrue(viewDir.exists(), "View with no manifest should not crash cleanup")
    }

    // --- Garbage timestamp fallback tests (Phase 3) ---

    private fun writeManifestWithGarbageTimestamp(viewDir: Path) {
        viewDir.resolve("manifest.json").writeText(
            """{"sessionId": "test", "timestamp": "garbage", "projectRoot": "/tmp", "scopes": [], "depHash": "abc", "dependencies": []}""",
        )
    }

    @Test
    fun testGarbageTimestampFallsBackToRecentLastModifiedAndRetains() {
        val env = SourcesMcpEnvironment(tempDir)
        val viewsDir = env.viewsDir
        val service = ViewCleanupService(env, maxAge = Duration.ofHours(1))

        // The unparseable timestamp must not escape as a DateTimeParseException; the recent
        // last-modified fallback keeps the directory within the retention period.
        val viewDir = viewsDir.resolve("garbage-recent-view")
        viewDir.createDirectories()
        writeManifestWithGarbageTimestamp(viewDir)

        service.cleanup()

        assertTrue(viewDir.exists(), "a recent directory with a garbage timestamp must be retained via fallback age")
    }

    @Test
    fun testGarbageTimestampFallsBackToOldLastModifiedAndCleans() {
        val env = SourcesMcpEnvironment(tempDir)
        val viewsDir = env.viewsDir
        val service = ViewCleanupService(env, maxAge = Duration.ofHours(1))

        val viewDir = viewsDir.resolve("garbage-old-view")
        viewDir.createDirectories()
        writeManifestWithGarbageTimestamp(viewDir)
        // Set the directory age after writing the manifest so the manifest write does not refresh it.
        Files.setLastModifiedTime(viewDir, FileTime.from(Instant.now().minusSeconds(7200)))

        service.cleanup()

        assertFalse(viewDir.exists(), "an old directory with a garbage timestamp must be eligible for cleanup via fallback age")
    }

    @Test
    fun testGarbageCollectionRunsAfterViewCleanup() {
        val env = SourcesMcpEnvironment(tempDir)
        val expiredView = createExpiredView(env.viewsDir, "gc-order-view")
        val collected = CountDownLatch(1)
        val collector = object : CasGarbageCollector(env, enabled = false) {
            override suspend fun collectGarbage(): CasGcResult {
                assertFalse(expiredView.exists(), "view cleanup must finish before CAS collection starts")
                collected.countDown()
                return emptyGcResult()
            }
        }
        val service = ViewCleanupService(
            env = env,
            maxAge = Duration.ofSeconds(1),
            cleanupInterval = Duration.ofHours(1),
            casGc = collector,
        )

        service.start()
        try {
            assertTrue(collected.await(2, TimeUnit.SECONDS), "initial GC cycle should run")
        } finally {
            service.stop()
        }
    }

    @Test
    fun testGarbageCollectionFailureDoesNotBreakCleanupLoop() {
        val env = SourcesMcpEnvironment(tempDir)
        val secondCollection = CountDownLatch(1)
        val calls = AtomicInteger()
        val collector = object : CasGarbageCollector(env, enabled = false) {
            override suspend fun collectGarbage(): CasGcResult {
                if (calls.incrementAndGet() == 1) throw IOException("simulated GC failure")
                secondCollection.countDown()
                return emptyGcResult()
            }
        }
        val service = ViewCleanupService(
            env = env,
            cleanupInterval = Duration.ofMillis(25),
            casGc = collector,
        )

        service.start()
        try {
            assertTrue(secondCollection.await(2, TimeUnit.SECONDS), "GC should retry on the next cleanup cycle")
            assertTrue(calls.get() >= 2)
        } finally {
            service.stop()
        }
    }

    private fun emptyGcResult() = CasGcResult(
        scannedViews = 0,
        referencedKeys = 0,
        candidates = 0,
        deletedEntries = 0,
        deletedTempDirs = 0,
        failedDeletions = 0,
        skippedEntries = 0,
        status = CasGcStatus.RAN,
    )

    private fun createExpiredView(viewsDir: Path, name: String): Path {
        val viewDir = viewsDir.resolve(name)
        viewDir.createDirectories()
        val oldTimestamp = Instant.now().minusSeconds(7200)
        viewDir.resolve("manifest.json").writeText("""{"sessionId": "test", "timestamp": "$oldTimestamp", "projectRoot": "/tmp", "scopes": [], "depHash": "abc", "dependencies": []}""")
        return viewDir
    }

    private fun waitUntil(timeout: Duration = Duration.ofSeconds(2), condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeout.toNanos()
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }

    private class RecordingCleanupService(
        env: SourcesMcpEnvironment,
        cleanupInterval: Duration,
        private val initialCleanup: CountDownLatch,
    ) : ViewCleanupService(env, maxAge = Duration.ofSeconds(1), cleanupInterval = cleanupInterval) {
        val cleanupCalls = AtomicInteger()

        override fun cleanup() {
            super.cleanup()
            cleanupCalls.incrementAndGet()
            initialCleanup.countDown()
        }
    }

    private class FailingFirstCleanupService(
        env: SourcesMcpEnvironment,
        cleanupInterval: Duration,
        private val secondCleanupCompleted: CountDownLatch,
    ) : ViewCleanupService(env, maxAge = Duration.ofSeconds(1), cleanupInterval = cleanupInterval) {
        val cleanupCalls = AtomicInteger()

        override fun cleanup() {
            val invocation = cleanupCalls.incrementAndGet()
            if (invocation == 1) throw IOException("simulated cleanup scan failure")
            super.cleanup()
            secondCleanupCompleted.countDown()
        }
    }
}
