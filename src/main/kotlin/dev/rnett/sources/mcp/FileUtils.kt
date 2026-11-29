package dev.rnett.sources.mcp

import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.DosFileAttributeView
import kotlin.io.path.exists

/**
 * File utilities for robust and atomic file operations.
 * Mirrored from `gradle-mcp`.
 */
object FileUtils {
    private val logger = LoggerFactory.getLogger(FileUtils::class.java)

    /**
     * Atomically moves a file/directory from [source] to [target] if it doesn't already exist.
     * If [target] exists, [source] is deleted to maintain idempotency.
     * This ensures concurrent processes don't observe partial states or conflict.
     */
    fun atomicMoveIfAbsent(source: Path, target: Path) {
        if (target.exists()) {
            logger.debug("Target already exists, deleting source: $source")
            deleteRecursively(source)
            return
        }

        try {
            Files.createDirectories(target.parent)
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: FileAlreadyExistsException) {
            logger.debug("Target already exists (CAS collision), deleting source: $source")
            deleteRecursively(source)
        } catch (e: UnsupportedOperationException) {
            logger.warn("Atomic move not supported, falling back to standard move: $source -> $target")
            try {
                // Not atomic, but better than nothing as a fallback
                Files.move(source, target)
            } catch (e2: FileAlreadyExistsException) {
                logger.debug("Target already exists after fallback move, deleting source: $source")
                deleteRecursively(source)
            } catch (e2: Exception) {
                throw IOException("Failed to move $source to $target after fallback", e2)
            }
        } catch (e: Exception) {
            logger.error("Failed to move $source to $target", e)
            throw e
        }
    }

    /**
     * Writes [text] to [target] so that readers see either the previous file or the complete new
     * one, never a partial write: the text goes to a sibling temp file, which is then atomically
     * moved over [target]. The temp file is removed if the write or the move fails.
     */
    fun writeTextAtomically(target: Path, text: String) {
        val temp = target.resolveSibling("${target.fileName}.tmp")
        try {
            Files.writeString(temp, text)
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            Files.deleteIfExists(temp)
            throw e
        }
    }

    /**
     * Recursively deletes the file or directory tree rooted at [path], clearing the read-only
     * attribute on every entry first. Git checkouts on Windows create read-only pack files under
     * `.git/objects/pack` that NIO refuses to delete while the attribute is set, which makes plain
     * `deleteRecursively()` fail with `AccessDeniedException`; clearing the attribute first makes
     * cleanup of downloaded sources work on Windows.
     */
    fun deleteRecursively(path: Path) {
        if (!path.exists(LinkOption.NOFOLLOW_LINKS)) return

        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                clearReadOnly(file)
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                clearReadOnly(dir)
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun clearReadOnly(path: Path) {
        try {
            Files.getFileAttributeView(path, DosFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
                ?.setReadOnly(false)
        } catch (e: UnsupportedOperationException) {
            // The DOS attribute view is only available on Windows; elsewhere files are not marked
            // read-only this way and the delete below proceeds normally.
        } catch (e: IOException) {
            // Best effort: if clearing the attribute fails, the subsequent delete reports the failure.
        }
    }
}
