package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Identifier
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StructuralReorganizationStepTest {
    @TempDir
    lateinit var tempDir: Path

    private val step = StructuralReorganizationStep()

    @Test
    fun standardJavaLayoutIsHoisted() = runTest {
        createFile("src/main/java/com/example/Api.java")

        step.apply(context(Ecosystem.JVM))

        assertTrue(tempDir.resolve("com/example/Api.java").exists(), "Java packages should be hoisted to the work root")
        assertFalse(tempDir.resolve("src").exists(), "The source layout tree should be removed after hoisting")
    }

    @Test
    fun resourcesRemainAfterJavaSourcesAreHoisted() = runTest {
        createFile("src/main/java/com/example/Api.java")
        createFile("src/main/resources/app.properties")

        step.apply(context(Ecosystem.JVM))

        assertTrue(tempDir.resolve("com/example/Api.java").exists(), "Java source should be hoisted")
        assertTrue(
            tempDir.resolve("src/main/resources/app.properties").exists(),
            "Resources outside the hoisted language root should remain",
        )
    }
    @Test
    fun kotlinLayoutIsHoisted() = runTest {
        createFile("src/main/kotlin/dev/example/Api.kt")

        step.apply(context(Ecosystem.JVM))

        assertTrue(tempDir.resolve("dev/example/Api.kt").exists(), "Kotlin packages should be hoisted to the work root")
        assertFalse(tempDir.resolve("src").exists(), "The source layout tree should be removed after hoisting")
    }

    @Test
    fun multipleJvmLanguageRootsAreMerged() = runTest {
        createFile("src/main/java/com/example/JavaApi.java")
        createFile("src/main/kotlin/com/example/KotlinApi.kt")

        step.apply(context(Ecosystem.JVM))

        assertTrue(tempDir.resolve("com/example/JavaApi.java").exists(), "Java source should survive package merging")
        assertTrue(tempDir.resolve("com/example/KotlinApi.kt").exists(), "Kotlin source should survive package merging")
    }

    @Test
    fun missingStandardLayoutIsUnchanged() = runTest {
        createFile("source/Api.kt")

        step.apply(context(Ecosystem.JVM))

        assertTrue(tempDir.resolve("source/Api.kt").exists(), "Non-standard JVM layout should remain unchanged")
        assertFalse(tempDir.resolve("src").exists(), "The step should not invent a source layout")
    }

    @Test
    fun nonJvmEcosystemIsUnchanged() = runTest {
        createFile("src/main/java/com/example/Api.java")

        step.apply(context(Ecosystem.NPM))

        assertTrue(tempDir.resolve("src/main/java/com/example/Api.java").exists(), "Non-JVM layouts should not be reorganized")
    }

    @Test
    fun scalaSourceRootIsHoisted() = runTest {
        createFile("src/main/scala/com/example/ScalaApi.scala")

        step.apply(context(Ecosystem.JVM))

        assertTrue(tempDir.resolve("com/example/ScalaApi.scala").exists(), "Scala sources should be hoisted to the work root")
        assertFalse(tempDir.resolve("src").exists(), "The source layout tree should be removed after hoisting")
    }

    @Test
    fun clojureSourceRootIsHoisted() = runTest {
        createFile("src/main/clojure/com/example/ClojureApi.clj")

        step.apply(context(Ecosystem.JVM))

        assertTrue(tempDir.resolve("com/example/ClojureApi.clj").exists(), "Clojure sources should be hoisted to the work root")
        assertFalse(tempDir.resolve("src").exists(), "The source layout tree should be removed after hoisting")
    }

    @Test
    fun fileCollisionDuringMergeThrows() = runTest {
        createFile("src/main/java/com/example/Dup.java")
        createFile("src/main/kotlin/com/example/Dup.java")

        val exception = assertFailsWith<FileAlreadyExistsException> {
            step.apply(context(Ecosystem.JVM))
        }

        // Verify exception was created for the colliding entry
        assertTrue(exception.message!!.contains("Dup.java"))
    }

    private fun createFile(relativePath: String) {
        val path = tempDir.resolve(relativePath)
        path.parent.createDirectories()
        path.writeText(relativePath)
    }

    private fun context(ecosystem: Ecosystem) = NormalizationContext(
        workDir = tempDir,
        packageId = Identifier("Maven", "dev.example", "example", "1.0.0"),
        ecosystem = ecosystem,
        provenance = ProvenanceKind.ARTIFACT,
        vcsSubdirectory = null,
    )
}
