package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Identifier
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExtractionFlatteningStepTest {
    @TempDir
    lateinit var tempDir: Path

    private val step = ExtractionFlatteningStep()
    private val packageId = Identifier("NPM", "", "example", "1.0.0")

    @Test
    fun singleWrapperDirectoryIsFlattened() = runTest {
        val wrapperDir = tempDir.resolve("package").createDirectory()
        wrapperDir.resolve("package.json").writeText("{}")
        wrapperDir.resolve("src").createDirectory().resolve("index.js").writeText("content")

        step.apply(context())

        assertFalse(wrapperDir.exists(), "Wrapper directory should be removed after flattening")
        assertEquals("{}", tempDir.resolve("package.json").readText())
        assertEquals("content", tempDir.resolve("src/index.js").readText())
    }

    @Test
    fun singleFileIsNotFlattened() = runTest {
        val sourceFile = tempDir.resolve("source.kt")
        sourceFile.writeText("content")

        step.apply(context())

        assertTrue(sourceFile.exists(), "A single top-level file should remain unchanged")
        assertEquals("content", sourceFile.readText())
    }

    @Test
    fun multipleEntriesAreNotFlattened() = runTest {
        val firstDir = tempDir.resolve("first").createDirectory()
        val secondDir = tempDir.resolve("second").createDirectory()
        firstDir.resolve("one.txt").writeText("one")
        secondDir.resolve("two.txt").writeText("two")

        step.apply(context())

        assertTrue(firstDir.resolve("one.txt").exists(), "First top-level directory should remain unchanged")
        assertTrue(secondDir.resolve("two.txt").exists(), "Second top-level directory should remain unchanged")
    }

    @Test
    fun emptyDirectoryIsNotChanged() = runTest {
        step.apply(context())

        assertTrue(tempDir.exists(), "Empty work directory should remain present")
        assertFalse(tempDir.resolve("package").exists(), "Flattening should not create entries")
    }

    private fun context() = NormalizationContext(
        workDir = tempDir,
        packageId = packageId,
        ecosystem = Ecosystem.NPM,
        provenance = ProvenanceKind.ARTIFACT,
        vcsSubdirectory = null,
    )
}
