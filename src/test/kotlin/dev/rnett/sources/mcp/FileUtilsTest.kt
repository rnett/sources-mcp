package dev.rnett.sources.mcp

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.DosFileAttributeView
import java.nio.file.attribute.DosFileAttributes
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileUtilsTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun testAtomicMoveIfAbsentSuccessful() {
        val source = tempDir.resolve("source")
        source.writeText("content")
        val target = tempDir.resolve("target")

        FileUtils.atomicMoveIfAbsent(source, target)

        assertTrue(target.exists(), "Target should exist")
        assertFalse(source.exists(), "Source should be moved")
        assertEquals("content", target.readText())
    }

    @Test
    fun testAtomicMoveIfAbsentCollision() {
        val source = tempDir.resolve("source_collision")
        source.writeText("new content")
        val target = tempDir.resolve("target_collision")
        target.writeText("original content")

        FileUtils.atomicMoveIfAbsent(source, target)

        assertTrue(target.exists(), "Target should still exist")
        assertFalse(source.exists(), "Source should be deleted on collision")
        assertEquals("original content", target.readText(), "Target content should not be overwritten")
    }

    @Test
    fun testAtomicMoveIfAbsentDirectory() {
        val source = tempDir.resolve("source_dir")
        source.createDirectory()
        source.resolve("file.txt").writeText("content")
        val target = tempDir.resolve("target_dir")

        FileUtils.atomicMoveIfAbsent(source, target)

        assertTrue(target.exists(), "Target directory should exist")
        assertTrue(target.resolve("file.txt").exists(), "Target subdirectory file should exist")
        assertFalse(source.exists(), "Source directory should be moved")
        assertEquals("content", target.resolve("file.txt").readText())
    }

    @Test
    fun testWriteTextAtomicallyCreatesFileAndLeavesNoTemp() {
        val target = tempDir.resolve("manifest.json")

        FileUtils.writeTextAtomically(target, "{\"a\":1}")

        assertEquals("{\"a\":1}", target.readText())
        assertEquals(listOf("manifest.json"), Files.list(tempDir).use { s -> s.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun testWriteTextAtomicallyReplacesExistingFile() {
        val target = tempDir.resolve("manifest.json")
        target.writeText("old")

        FileUtils.writeTextAtomically(target, "new")

        assertEquals("new", target.readText())
        assertFalse(tempDir.resolve("manifest.json.tmp").exists(), "Temp file should not remain")
    }

    @Test
    fun testWriteTextAtomicallyRemovesTempWhenMoveFails() {
        // A non-empty directory at the target makes the replacing move fail after the temp file is written.
        val target = tempDir.resolve("occupied")
        target.createDirectory()
        target.resolve("child.txt").writeText("content")

        assertFailsWith<java.io.IOException> { FileUtils.writeTextAtomically(target, "new") }

        assertFalse(tempDir.resolve("occupied.tmp").exists(), "Temp file should be removed on failure")
        assertTrue(target.resolve("child.txt").exists(), "Existing target should be untouched")
    }

    @Test
    fun testDeleteRecursivelyClearsReadOnlyFiles() {
        val dir = tempDir.resolve("readonly_dir")
        dir.createDirectory()
        val packFile = dir.resolve("pack.pack")
        packFile.writeText("content")

        // Git checkouts on Windows mark pack files read-only; mark the file the same way when the
        // platform supports the DOS attribute view (on other platforms the delete is trivial).
        val view = Files.getFileAttributeView(packFile, DosFileAttributeView::class.java)
        if (view != null) {
            view.setReadOnly(true)
            assertTrue(Files.readAttributes(packFile, DosFileAttributes::class.java).isReadOnly)
        }

        FileUtils.deleteRecursively(dir)

        assertFalse(dir.exists(), "Directory containing read-only files should be deleted")
    }
}
