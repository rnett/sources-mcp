package dev.rnett.sources.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class FileLockManagerTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun testConcurrentAcquisition() = runTest {
        val lockFile = tempDir.resolve("test.lock")
        val counter = AtomicInteger(0)
        val jobs = (1..5).map {
            async(Dispatchers.IO) {
                FileLockManager.withLock(lockFile) {
                    val current = counter.incrementAndGet()
                    Thread.sleep(100)
                    assertEquals(1, current, "lock blocks must be mutually exclusive")
                    assertEquals(1, counter.get(), "only one lock block may run at a time")
                    counter.decrementAndGet()
                }
            }
        }
        jobs.awaitAll()
        assertEquals(0, counter.get())
    }

    @Test
    fun testTimeout() = runTest {
        val lockFile = tempDir.resolve("timeout.lock")
        val acquired = CountDownLatch(1)
        val release = CountDownLatch(1)
        val job = async(Dispatchers.IO) {
            FileLockManager.withLock(lockFile) {
                acquired.countDown()
                release.await(2, TimeUnit.SECONDS)
            }
        }
        assertTrue(acquired.await(2, TimeUnit.SECONDS))
        assertFailsWith<IOException> {
            FileLockManager.withLock(lockFile, timeout = 100.milliseconds, pollDelay = 10.milliseconds) {}
        }
        release.countDown()
        job.await()
    }

    @Test
    fun testWithLockSuspendOrNullRunsWhenFreeAndReturnsNullWhenBusy() = runTest {
        val lockFile = tempDir.resolve("single-attempt.lock")
        assertEquals("ran", FileLockManager.withLockSuspendOrNull(lockFile) { "ran" })

        val acquired = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = async(Dispatchers.IO) {
            FileLockManager.withLock(lockFile) {
                acquired.countDown()
                release.await(2, TimeUnit.SECONDS)
            }
        }
        assertTrue(acquired.await(2, TimeUnit.SECONDS))
        assertEquals(null, FileLockManager.withLockSuspendOrNull(lockFile) { "unexpected" })
        release.countDown()
        holder.await()
    }

    @Test
    fun testAcquisitionFailuresAreWrappedButBlockFailuresPassThroughUnchanged() = runTest {
        val notDirectory = tempDir.resolve("not-directory").also { it.writeText("file") }
        val acquisition = assertFailsWith<LockAcquisitionException> {
            FileLockManager.withLock(
                notDirectory.resolve("lock"),
                timeout = 0.milliseconds,
                pollDelay = 1.milliseconds,
            ) {}
        }
        assertTrue(acquisition.cause is IOException)

        val blockFailure = IOException("from block")
        var executions = 0
        val propagated = assertFailsWith<IOException> {
            FileLockManager.withLock(tempDir.resolve("block.lock")) {
                executions++
                throw blockFailure
            }
        }
        assertSame(blockFailure, propagated)
        assertEquals(1, executions)
    }

    @Test
    fun testNestedAcquisitionFailureIsNotRetriedOrRewrappedByOuterLock() = runTest {
        val notDirectory = tempDir.resolve("nested-not-directory").also { it.writeText("file") }
        var executions = 0
        var nested: LockAcquisitionException? = null
        val propagated = assertFailsWith<LockAcquisitionException> {
            FileLockManager.withLockSuspend(tempDir.resolve("outer.lock")) {
                executions++
                try {
                    FileLockManager.withLockSuspend(
                        notDirectory.resolve("inner.lock"),
                        timeout = 0.milliseconds,
                        pollDelay = 1.milliseconds,
                    ) {}
                } catch (exception: LockAcquisitionException) {
                    nested = exception
                    throw exception
                }
            }
        }
        assertSame(nested, propagated)
        assertEquals(1, executions)
    }

    @Test
    fun testLosingSameJvmAttemptDoesNotReleaseHeldOsLock() = runTest {
        val lockFile = tempDir.resolve("barrier.lock")
        val acquired = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = async(Dispatchers.IO) {
            FileLockManager.withLock(lockFile) {
                acquired.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        assertTrue(acquired.await(2, TimeUnit.SECONDS))
        assertEquals(null, FileLockManager.withLockSuspendOrNull(lockFile) { Unit })
        assertFalse(probeCanAcquire(lockFile), "independent process must not acquire while the holder is active")

        release.countDown()
        holder.await()
        assertTrue(probeCanAcquire(lockFile), "independent process must acquire after the holder releases")
    }

    private suspend fun probeCanAcquire(lockFile: Path): Boolean = withContext(Dispatchers.IO) {
        val source = tempDir.resolve("LockProbe.java")
        source.writeText(
            """
            import java.nio.channels.FileChannel;
            import java.nio.channels.FileLock;
            import java.nio.file.Path;
            import java.nio.file.StandardOpenOption;
            public class LockProbe {
                public static void main(String[] args) throws Exception {
                    try (FileChannel channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                        FileLock lock = channel.tryLock();
                        System.out.print(lock != null);
                        if (lock != null) lock.release();
                    }
                }
            }
            """.trimIndent()
        )
        val javaExecutable = Path.of(System.getProperty("java.home"), "bin", if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
        val process = ProcessBuilder(javaExecutable.toString(), source.toString(), lockFile.toString())
            .redirectErrorStream(true)
            .start()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("lock probe timed out")
        }
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.exitValue(), output)
        output.trim().toBooleanStrict()
    }
}
