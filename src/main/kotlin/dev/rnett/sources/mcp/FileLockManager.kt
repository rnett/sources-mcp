package dev.rnett.sources.mcp

import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Manages file-based advisory locks with timeout and retry logic.
 * Mirrored from `gradle-mcp` for robust concurrent access on Windows.
 */
object FileLockManager {
    private val logger = LoggerFactory.getLogger(FileLockManager::class.java)

    /**
     * Executes the given [block] while holding an exclusive lock on [lockFile].
     *
     * @param lockFile The path to the lock file.
     * @param timeout The maximum time to wait for the lock. Defaults to 60s.
     * @param pollDelay The time to wait between lock acquisition attempts. Defaults to 500ms.
     * @throws IOException If the lock cannot be acquired within the timeout or if an I/O error occurs.
     */
    fun <T> withLock(
        lockFile: Path,
        timeout: Duration = 60.seconds,
        pollDelay: Duration = 500.milliseconds,
        block: () -> T
    ): T {
        val start = System.currentTimeMillis()
        val timeoutMillis = timeout.inWholeMilliseconds

        while (true) {
            try {
                tryWithLock(lockFile, block)?.let { return it.value }
            } catch (e: IOException) {
                if (System.currentTimeMillis() - start > timeoutMillis) throw e
            }

            if (System.currentTimeMillis() - start > timeoutMillis) {
                throw IOException("Timeout acquiring lock on $lockFile after $timeout")
            }

            Thread.sleep(pollDelay.inWholeMilliseconds)
        }
    }

    suspend fun <T> withLockSuspend(
        lockFile: Path,
        timeout: Duration = 60.seconds,
        pollDelay: Duration = 500.milliseconds,
        block: suspend () -> T,
    ): T {
        val start = System.currentTimeMillis()
        val timeoutMillis = timeout.inWholeMilliseconds

        while (true) {
            try {
                tryWithLockSuspend(lockFile, block)?.let { return it.value }
            } catch (e: IOException) {
                if (System.currentTimeMillis() - start > timeoutMillis) throw e
            }

            if (System.currentTimeMillis() - start > timeoutMillis) {
                throw IOException("Timeout acquiring lock on $lockFile after $timeout")
            }

            delay(pollDelay)
        }
    }

    private fun <T> tryWithLock(lockFile: Path, block: () -> T): LockResult<T>? {
        Files.createDirectories(lockFile.parent)
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            val lock = tryAcquire(channel) ?: return null
            return try {
                LockResult(block())
            } finally {
                lock.release()
            }
        }
    }

    private suspend fun <T> tryWithLockSuspend(lockFile: Path, block: suspend () -> T): LockResult<T>? {
        Files.createDirectories(lockFile.parent)
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            val lock = tryAcquire(channel) ?: return null
            return try {
                LockResult(block())
            } finally {
                lock.release()
            }
        }
    }

    private fun tryAcquire(channel: FileChannel) = try {
        channel.tryLock()
    } catch (_: OverlappingFileLockException) {
        null
    } catch (exception: IOException) {
        if (exception.message?.contains("access is denied", ignoreCase = true) == true) {
            null
        } else {
            throw exception
        }
    }

    private data class LockResult<T>(val value: T)
}
