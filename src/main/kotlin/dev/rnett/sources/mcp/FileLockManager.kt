package dev.rnett.sources.mcp

import kotlinx.coroutines.delay
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class LockAcquisitionException(cause: IOException) : IOException(cause.message, cause)

class HeldLock internal constructor(private val releaseAction: () -> Unit) {
    private val released = AtomicBoolean(false)

    fun release() {
        check(released.compareAndSet(false, true)) { "Lock has already been released" }
        releaseAction()
    }
}

/** Manages process-wide file-based advisory locks with timeout and retry logic. */
object FileLockManager {
    private data class ChannelEntry(
        val path: Path,
        val channel: FileChannel,
        var usages: Int,
    )

    private val registry = mutableMapOf<Path, ChannelEntry>()

    fun acquire(
        lockFile: Path,
        timeout: Duration = 60.seconds,
        pollDelay: Duration = 500.milliseconds,
    ): HeldLock {
        val started = TimeSource.Monotonic.markNow()
        var lastFailure: LockAcquisitionException? = null
        while (true) {
            try {
                tryAcquireOnce(lockFile)?.let { return it }
            } catch (exception: LockAcquisitionException) {
                lastFailure = exception
            }

            if (started.elapsedNow() >= timeout) {
                throw lastFailure ?: LockAcquisitionException(
                    IOException("Timeout acquiring lock on $lockFile after $timeout")
                )
            }
            Thread.sleep(pollDelay.inWholeMilliseconds)
        }
    }

    suspend fun acquireSuspend(
        lockFile: Path,
        timeout: Duration = 60.seconds,
        pollDelay: Duration = 500.milliseconds,
    ): HeldLock {
        val started = TimeSource.Monotonic.markNow()
        var lastFailure: LockAcquisitionException? = null
        while (true) {
            try {
                tryAcquireOnce(lockFile)?.let { return it }
            } catch (exception: LockAcquisitionException) {
                lastFailure = exception
            }

            if (started.elapsedNow() >= timeout) {
                throw lastFailure ?: LockAcquisitionException(
                    IOException("Timeout acquiring lock on $lockFile after $timeout")
                )
            }
            delay(pollDelay)
        }
    }

    fun tryAcquireOrNull(lockFile: Path): HeldLock? = tryAcquireOnce(lockFile)

    fun <T> withLock(
        lockFile: Path,
        timeout: Duration = 60.seconds,
        pollDelay: Duration = 500.milliseconds,
        block: () -> T,
    ): T {
        val heldLock = acquire(lockFile, timeout, pollDelay)
        return try {
            block()
        } finally {
            heldLock.release()
        }
    }

    suspend fun <T> withLockSuspend(
        lockFile: Path,
        timeout: Duration = 60.seconds,
        pollDelay: Duration = 500.milliseconds,
        block: suspend () -> T,
    ): T {
        val heldLock = acquireSuspend(lockFile, timeout, pollDelay)
        return try {
            block()
        } finally {
            heldLock.release()
        }
    }

    suspend fun <T> withLockSuspendOrNull(lockFile: Path, block: suspend () -> T): T? {
        val heldLock = tryAcquireOrNull(lockFile) ?: return null
        return try {
            block()
        } finally {
            heldLock.release()
        }
    }

    private fun tryAcquireOnce(lockFile: Path): HeldLock? {
        val entry = try {
            reserveChannel(lockFile)
        } catch (exception: IOException) {
            throw LockAcquisitionException(exception)
        }

        var lock: FileLock? = null
        try {
            lock = try {
                entry.channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } catch (exception: IOException) {
                if (exception.message?.contains("access is denied", ignoreCase = true) == true) {
                    null
                } else {
                    throw exception
                }
            }

            if (lock == null) return null
            val acquiredLock = lock
            return HeldLock { releaseHeldLock(acquiredLock, entry) }
        } catch (exception: IOException) {
            throw LockAcquisitionException(exception)
        } finally {
            if (lock == null) {
                try {
                    releaseChannelUsage(entry)
                } catch (exception: IOException) {
                    throw LockAcquisitionException(exception)
                }
            }
        }
    }

    private fun reserveChannel(lockFile: Path): ChannelEntry {
        val normalizedPath = lockFile.toAbsolutePath().normalize()
        Files.createDirectories(requireNotNull(normalizedPath.parent))
        synchronized(registry) {
            val existing = registry[normalizedPath]
            if (existing != null) {
                existing.usages++
                return existing
            }
            val channel = FileChannel.open(normalizedPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            return ChannelEntry(normalizedPath, channel, usages = 1).also { registry[normalizedPath] = it }
        }
    }

    private fun releaseHeldLock(lock: FileLock, entry: ChannelEntry) {
        var failure: IOException? = null
        try {
            lock.release()
        } catch (exception: IOException) {
            failure = exception
        }
        try {
            releaseChannelUsage(entry)
        } catch (exception: IOException) {
            if (failure == null) failure = exception else failure.addSuppressed(exception)
        }
        failure?.let { throw it }
    }

    private fun releaseChannelUsage(entry: ChannelEntry) {
        synchronized(registry) {
            check(entry.usages > 0) { "Lock channel usage underflow for ${entry.path}" }
            entry.usages--
            if (entry.usages == 0) {
                registry.remove(entry.path, entry)
                entry.channel.close()
            }
        }
    }
}
