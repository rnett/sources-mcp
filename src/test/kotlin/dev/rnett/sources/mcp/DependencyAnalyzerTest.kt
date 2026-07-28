package dev.rnett.sources.mcp

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

class DependencyAnalyzerTest {

    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var testHomeDir: Path

    private val testEnv by lazy { SourcesMcpEnvironment(testHomeDir) }
    private val testCacheService by lazy { DependencyCacheService(testEnv) }
    private val analyzer by lazy { DependencyAnalyzer(testCacheService) }

    @Test
    fun testAnalyzeEmptyDirectory() {
        assertFailsWith<IllegalArgumentException> {
            analyzer.analyzeDependencies(tempDir)
        }
    }

    @Test
    fun testAnalyzeNonExistentDirectory() {
        assertFailsWith<IllegalArgumentException> {
            analyzer.analyzeDependencies(tempDir.resolve("non-existent"))
        }
    }

    @Test
    fun testAnalyzeGradleProject() {
        tempDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'java'
            }
            repositories {
                mavenCentral()
            }
            dependencies {
                implementation 'org.apache.commons:commons-lang3:3.12.0'
            }
        """.trimIndent()
        )

        val result = analyzer.analyzeDependencies(tempDir)

        assertNotNull(result)
        val projects = result.result.projects
        assertNotNull(projects.find { it.id.type == "Gradle" })
    }

    @Test
    fun testAnalyzeNpmProject() {
        val project = testProject(tempDir.resolve("npm-project")) {
            npm {
                name("sample-npm-project")
                addDependency("lodash", "4.17.21")
            }
        }

        val result = analyzer.analyzeDependencies(project.root)

        assertNotNull(result)
        val projects = result.result.projects
        assertNotNull(projects.find { it.id.type == "NPM" })
    }

    @Test
    fun testCentralCaching() {
        tempDir.resolve("pom.xml").writeText(
            """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>dev.rnett</groupId>
                <artifactId>caching-test</artifactId>
                <version>1.0.0</version>
            </project>
        """.trimIndent()
        )

        // First run - should analyze
        val result1 = analyzer.analyzeDependencies(tempDir)
        assertNotNull(result1)

        // Second run - should hit cache
        val result2 = analyzer.analyzeDependencies(tempDir)
        assertNotNull(result2)

        // Compare relevant parts of the result to ensure it's effectively the same
        assertEquals(result1.result.projects.map { it.id }, result2.result.projects.map { it.id })

        // Modify file - should re-analyze
        tempDir.resolve("pom.xml").writeText(
            """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>dev.rnett</groupId>
                <artifactId>caching-test-modified</artifactId>
                <version>1.0.0</version>
            </project>
        """.trimIndent()
        )

        val result3 = analyzer.analyzeDependencies(tempDir)
        assertNotNull(result3)

        val projects1 = result1.result.projects
        val projects3 = result3.result.projects

        println("Projects 1: ${projects1.map { it.id }}")
        println("Projects 3: ${projects3.map { it.id }}")

        assert(projects1.map { it.id.name } != projects3.map { it.id.name })
    }

    @Test
    fun testComputeDepHashSameForSameFiles() {
        val projectDir = tempDir.resolve("hash-same")
        createPomProject(projectDir, "same-project")

        val hash1 = analyzer.computeDepHash(projectDir)
        val hash2 = analyzer.computeDepHash(projectDir)

        assertEquals(hash1, hash2)
    }

    @Test
    fun testComputeDepHashDifferentWhenFilesChange() {
        val projectDir = tempDir.resolve("hash-diff")
        createPomProject(projectDir, "diff-project")

        val hash1 = analyzer.computeDepHash(projectDir)

        projectDir.resolve("pom.xml").writeText(
            """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>dev.rnett</groupId>
                <artifactId>diff-project-modified</artifactId>
                <version>1.0.0</version>
            </project>
            """.trimIndent()
        )

        val hash2 = analyzer.computeDepHash(projectDir)

        assertNotEquals(hash1, hash2)
    }

    @Test
    fun testComputeDepHashWithEmptyManagedFiles() {
        val emptyDir = tempDir.resolve("empty-managed")
        emptyDir.toFile().mkdirs()

        val hash = analyzer.computeDepHash(emptyDir)

        val expectedEmptyHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        assertEquals(expectedEmptyHash, hash)
    }

    private fun createPomProject(dir: Path, artifactId: String) {
        dir.toFile().mkdirs()
        dir.resolve("pom.xml").writeText(
            """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>dev.rnett</groupId>
                <artifactId>$artifactId</artifactId>
                <version>1.0.0</version>
            </project>
            """.trimIndent()
        )
    }
}
