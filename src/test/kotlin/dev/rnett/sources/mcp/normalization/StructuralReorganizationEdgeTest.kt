package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.ossreviewtoolkit.model.Identifier
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StructuralReorganizationEdgeTest {
    @TempDir
    lateinit var tempDir: Path

    private val step = StructuralReorganizationStep()

    @Test
    fun srcMainResourcesMarkerHandlingPreserved() = runTest {
        // src/main/resources should be preserved even after java/kotlin roots are hoisted
        createFile("src/main/java/com/example/Api.java", "java")
        createFile("src/main/kotlin/com/example/KotlinApi.kt", "kotlin")
        createFile("src/main/resources/app.properties", "app.name=demo")
        createFile("src/main/resources/META-INF/services/com.example.Service", "impl")
        val beforeResources = tempDir.resolve("src/main/resources/app.properties").readText()
        step.apply(context(Ecosystem.JVM))
        assertTrue(tempDir.resolve("com/example/Api.java").exists(), "Java should be hoisted")
        assertTrue(tempDir.resolve("com/example/KotlinApi.kt").exists(), "Kotlin should be hoisted")
        assertTrue(tempDir.resolve("src/main/resources/app.properties").exists(), "resources should be preserved")
        assertEquals(beforeResources, tempDir.resolve("src/main/resources/app.properties").readText())
        assertTrue(tempDir.resolve("src/main/resources/META-INF/services/com.example.Service").exists())
    }

    @Test
    fun resourcesOnlyWithoutLanguageRootPreserved() = runTest {
        createFile("src/main/resources/app.properties", "value")
        step.apply(context(Ecosystem.JVM))
        assertTrue(tempDir.resolve("src/main/resources/app.properties").exists(), "resources without language root should remain")
        assertTrue(tempDir.resolve("src").exists(), "src should still exist when only resources present")
    }

    @Test
    fun emptyDirectoryIdempotence() = runTest {
        createFile("src/main/java/com/example/Api.java", "java")
        step.apply(context(Ecosystem.JVM))
        assertTrue(tempDir.resolve("com/example/Api.java").exists())
        assertFalse(tempDir.resolve("src/main/java").exists(), "java root should be deleted")
        assertFalse(tempDir.resolve("src/main").exists(), "src/main should be deleted when empty")
        assertFalse(tempDir.resolve("src").exists(), "src should be deleted when empty")
        // Idempotence: second run should be no-op and not throw
        step.apply(context(Ecosystem.JVM))
        assertTrue(tempDir.resolve("com/example/Api.java").exists(), "second run should preserve hoisted files")
        assertFalse(tempDir.resolve("src").exists())
    }

    @Test
    fun emptySourceRootsNoOpIdempotent() = runTest {
        // Empty src/main/java directory without files
        tempDir.resolve("src/main/java").createDirectories()
        tempDir.resolve("src/main/resources").createDirectories()
        tempDir.resolve("src/main/resources/keep.txt").writeText("keep")
        step.apply(context(Ecosystem.JVM))
        // No source file to hoist, so nothing should be moved; resources preserved
        assertTrue(tempDir.resolve("src/main/resources/keep.txt").exists())
        // Second run idempotent
        step.apply(context(Ecosystem.JVM))
        assertTrue(tempDir.resolve("src/main/resources/keep.txt").exists())
    }

    @Test
    fun symlinkHandlingDoesNotFollowOrBreak() = runTest {
        createFile("src/main/java/com/example/Real.java", "real")
        createFile("src/main/resources/real.properties", "real")
        val linkTarget = tempDir.resolve("src/main/java/com/example/Real.java")
        val linkPath = tempDir.resolve("src/main/java/com/example/Link.java")
        val symlinkCreated = try {
            Files.createSymbolicLink(linkPath, linkTarget)
            true
        } catch (_: Exception) {
            false
        }
        if (!symlinkCreated) {
            // Symlinks not supported (Windows without privilege) - verify hoisting still works
            step.apply(context(Ecosystem.JVM))
            assertTrue(tempDir.resolve("com/example/Real.java").exists(), "Real file should be hoisted even without symlink")
            return@runTest
        }
        assertTrue(Files.isSymbolicLink(linkPath), "precondition: symlink should exist")
        step.apply(context(Ecosystem.JVM))
        // After hoisting, either symlink is preserved as symlink or copied; key invariant: no crash and Real.java hoisted
        assertTrue(tempDir.resolve("com/example/Real.java").exists(), "Real.java should be hoisted")
        // The symlink handling: StructuralReorganizationStep uses NOFOLLOW_LINKS and Files.move; symlink should be moved as link
        val movedLink = tempDir.resolve("com/example/Link.java")
        assertTrue(movedLink.exists() || Files.isSymbolicLink(movedLink), "Symlink should be moved to work root or preserved")
        // Resources preserved
        assertTrue(tempDir.resolve("src/main/resources/real.properties").exists())
    }

    @Test
    fun nonJvmSymlinkUnchanged() = runTest {
        createFile("src/main/java/com/example/Api.java", "java")
        val linkPath = tempDir.resolve("link-to-api")
        val target = tempDir.resolve("src/main/java/com/example/Api.java")
        val symlinkCreated = try {
            Files.createSymbolicLink(linkPath, target)
            true
        } catch (_: Exception) {
            false
        }
        step.apply(context(Ecosystem.NPM))
        assertTrue(tempDir.resolve("src/main/java/com/example/Api.java").exists(), "Non-JVM should not reorganize")
        if (symlinkCreated) {
            assertTrue(Files.isSymbolicLink(linkPath) || linkPath.exists(), "symlink should remain for non-JVM")
        }
    }

    private fun createFile(relative: String, content: String) {
        val path = tempDir.resolve(relative)
        path.parent.createDirectories()
        path.writeText(content)
    }

    private fun context(ecosystem: Ecosystem) = NormalizationContext(
        workDir = tempDir,
        packageId = Identifier("Maven", "dev.example", "example", "1.0.0"),
        ecosystem = ecosystem,
        provenance = ProvenanceKind.ARTIFACT,
        vcsSubdirectory = null,
    )
}
