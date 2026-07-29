package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Identifier
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlobalPruningStepTest {
    @TempDir
    lateinit var tempDir: Path

    private val step = GlobalPruningStep()

    @Test
    fun vcsDirectoriesAreRemoved() = runTest {
        tempDir.resolve(".git/objects/data").createFile("git")
        tempDir.resolve("nested/.svn/entries").createFile("svn")
        tempDir.resolve("source.kt").writeText("source")

        step.apply(context())

        assertFalse(tempDir.resolve(".git").exists(), "Git metadata should be removed")
        assertFalse(tempDir.resolve("nested/.svn").exists(), "Nested SVN metadata should be removed")
        assertTrue(tempDir.resolve("source.kt").exists(), "Source files should remain")
    }

    @Test
    fun compiledBytecodeIsRemoved() = runTest {
        tempDir.resolve("build/classes/Main.class").createFile("bytecode")
        tempDir.resolve("native/module.o").createFile("object")
        tempDir.resolve("src/Main.kt").createFile("source")

        step.apply(context())

        assertFalse(tempDir.resolve("build/classes/Main.class").exists(), "JVM bytecode should be removed")
        assertFalse(tempDir.resolve("native/module.o").exists(), "Native object files should be removed")
        assertTrue(tempDir.resolve("src/Main.kt").exists(), "Source files should remain")
    }

    @Test
    fun jarFilesAreRemoved() = runTest {
        tempDir.resolve("build/libs/example.jar").createFile("archive")
        tempDir.resolve("src/Main.kt").createFile("source")

        step.apply(context())

        assertFalse(tempDir.resolve("build/libs/example.jar").exists(), "Compiled JAR files should be removed")
        assertTrue(tempDir.resolve("src/Main.kt").exists(), "Source files should remain")
    }
    @Test
    fun ideConfigsAreRemoved() = runTest {
        tempDir.resolve(".idea/workspace.xml").createFile("idea")
        tempDir.resolve("module.iml").writeText("module")
        tempDir.resolve("project.ipr").writeText("project")

        step.apply(context())

        assertFalse(tempDir.resolve(".idea").exists(), "IDE directories should be removed")
        assertFalse(tempDir.resolve("module.iml").exists(), "IML files should be removed")
        assertFalse(tempDir.resolve("project.ipr").exists(), "IPR files should be removed")
    }

    @Test
    fun multipleNoisePatternsAreRemovedTogether() = runTest {
        tempDir.resolve("node_modules/pkg/index.js").createFile("dependency")
        tempDir.resolve("assets/logo.png").createFile("image")
        tempDir.resolve("dist/app.min.js").createFile("minified")
        tempDir.resolve("gradlew").writeText("wrapper")
        tempDir.resolve("src/app.js").createFile("source")

        step.apply(context())

        assertFalse(tempDir.resolve("node_modules").exists(), "Local dependencies should be removed")
        assertFalse(tempDir.resolve("assets/logo.png").exists(), "Media should be removed")
        assertFalse(tempDir.resolve("dist/app.min.js").exists(), "Minified files should be removed")
        assertFalse(tempDir.resolve("gradlew").exists(), "Build wrappers should be removed")
        assertTrue(tempDir.resolve("src/app.js").exists(), "Unmatched source files should remain")
    }

    @Test
    fun noMatchingFilesLeavesTreeUnchanged() = runTest {
        tempDir.resolve("src/Main.kt").createFile("source")
        tempDir.resolve("README.md").writeText("readme")
        val before = snapshot(tempDir)

        step.apply(context())

        assertEquals(before, snapshot(tempDir), "A tree without global noise should remain unchanged")
    }

    private fun context() = NormalizationContext(
        workDir = tempDir,
        packageId = Identifier("Maven", "dev.rnett", "example", "1.0.0"),
        ecosystem = Ecosystem.JVM,
        provenance = ProvenanceKind.ARTIFACT,
        vcsSubdirectory = null,
    )

    private fun Path.createFile(content: String): Path {
        parent.createDirectories()
        writeText(content)
        return this
    }

    private fun snapshot(root: Path): List<String> = java.nio.file.Files.walk(root).use { paths ->
        paths.map { root.relativize(it).toString() }.sorted().toList()
    }
}
