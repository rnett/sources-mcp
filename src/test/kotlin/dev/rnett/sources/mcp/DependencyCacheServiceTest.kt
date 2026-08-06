package dev.rnett.sources.mcp

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.analyzer.PackageManager
import org.ossreviewtoolkit.model.config.RepositoryConfiguration
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Direct verification of [DependencyCacheService.calculateCacheKey] against the contract in the
 * "Caching Dependency Results" requirement: the key hashes only actual files (directory entries
 * in [Analyzer.ManagedFileInfo] MUST NOT affect it), is sensitive to file content, and is
 * invariant to input ordering. The empty-input baseline is kept as regression context.
 */
class DependencyCacheServiceTest {

    @TempDir
    lateinit var tempDir: Path

    private val repositoryConfiguration = RepositoryConfiguration()

    private fun calculateKey(files: List<Path>, managerId: String = "TestManager"): String =
        DependencyCacheService.calculateCacheKey(
            Analyzer.ManagedFileInfo(
                absoluteProjectPath = tempDir.toFile(),
                managedFiles = mapOf(packageManager(managerId) to files.map { it.toFile() }),
                repositoryConfiguration = repositoryConfiguration,
            )
        )

    private fun packageManager(id: String): PackageManager {
        val manager = mockk<PackageManager>()
        every { manager.descriptor.id } returns id
        return manager
    }

    @Test
    fun testEmptyInputBaselineIsSha256OfEmptyInput() {
        val key = DependencyCacheService.calculateCacheKey(
            Analyzer.ManagedFileInfo(tempDir.toFile(), emptyMap(), repositoryConfiguration)
        )
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", key)
    }

    @Test
    fun testDirectoryEntriesAreSkipped() {
        val fileA = tempDir.resolve("a.txt").apply { writeText("content a") }
        val dir = tempDir.resolve("subdir").apply { createDirectories() }

        assertEquals(calculateKey(listOf(fileA)), calculateKey(listOf(fileA, dir)))
    }

    @Test
    fun testDirectoryOnlyEntriesEqualEmptyList() {
        val dir = tempDir.resolve("subdir").apply { createDirectories() }

        assertEquals(calculateKey(emptyList()), calculateKey(listOf(dir)))
    }

    @Test
    fun testKeyChangesWhenFileContentChanges() {
        val file = tempDir.resolve("content.txt")
        file.writeText("version one")
        val before = calculateKey(listOf(file))

        file.writeText("version two")
        val after = calculateKey(listOf(file))

        assertNotEquals(before, after)
    }

    @Test
    fun testKeyIsInvariantToFileOrder() {
        val fileA = tempDir.resolve("a.txt").apply { writeText("aaa") }
        val fileB = tempDir.resolve("b.txt").apply { writeText("bbb") }

        assertEquals(calculateKey(listOf(fileA, fileB)), calculateKey(listOf(fileB, fileA)))
    }
}
