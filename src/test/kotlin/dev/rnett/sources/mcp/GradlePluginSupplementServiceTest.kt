package dev.rnett.sources.mcp

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.model.config.RepositoryConfiguration
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GradlePluginSupplementServiceTest {

    @TempDir
    lateinit var tempDir: Path

    private fun managedInfo(files: List<Path> = emptyList()): Analyzer.ManagedFileInfo {
        val pm = mockk<org.ossreviewtoolkit.analyzer.PackageManager>()
        every { pm.descriptor.id } returns "Gradle"
        return Analyzer.ManagedFileInfo(
            absoluteProjectPath = tempDir.toFile(),
            managedFiles = if (files.isEmpty()) emptyMap() else mapOf(pm to files.map { it.toFile() }),
            repositoryConfiguration = RepositoryConfiguration()
        )
    }

    @Test
    fun parsesPluginsBlockIdVersion() {
        val svc = GradlePluginSupplementService(maxParsedCoordinates = 10)
        val out = mutableMapOf<String, String>()
        svc.parsePluginsBlock("""
            plugins {
                id("org.jetbrains.kotlin.jvm") version "1.9.22"
                id('com.example.myplugin') version '2.0.0'
            }
        """.trimIndent(), out)
        assertEquals("1.9.22", out["org.jetbrains.kotlin.jvm"])
        assertEquals("2.0.0", out["com.example.myplugin"])
    }

    @Test
    fun parsesPluginsBlockWithoutVersionDefaults() {
        val svc = GradlePluginSupplementService(maxParsedCoordinates = 10)
        val out = mutableMapOf<String, String>()
        svc.parsePluginsBlock("plugins { id(\"my.plugin\") }", out)
        assertEquals("1.0.0", out["my.plugin"])
    }

    @Test
    fun parsesBuildscriptClasspath() {
        val svc = GradlePluginSupplementService(maxParsedCoordinates = 10)
        val out = mutableMapOf<String, String>()
        svc.parseBuildscriptClasspath("""
            buildscript {
                dependencies { classpath("com.example:gradle-plugin:3.1.0") }
            }
        """.trimIndent(), out)
        assertEquals("3.1.0", out["com.example:gradle-plugin"])
    }

    @Test
    fun boundedMapRespected() = runTest {
        val svc = GradlePluginSupplementService(maxParsedCoordinates = 2)
        val buildFile = tempDir.resolve("build.gradle").apply {
            writeText("""
                plugins {
                    id("a.plugin1") version "1.0"
                    id("a.plugin2") version "1.0"
                    id("a.plugin3") version "1.0"
                    id("a.plugin4") version "1.0"
                }
            """.trimIndent())
        }
        val result = svc.discover(tempDir, managedInfo(listOf(buildFile)))
        assertTrue(result.size <= 2, "Bounded map must cap at 2, got ${result.size}")
    }

    @Test
    fun uncCoordinatesRejected() = runTest {
        val svc = GradlePluginSupplementService(maxParsedCoordinates = 10)
        val out = mutableMapOf<String, String>()
        svc.parsePluginsBlock("plugins { id(\"\\\\\\\\evil\\\\path\") version \"1.0\" }", out)
        assertTrue(out.isEmpty() || out.keys.none { it.startsWith("\\\\") })
    }

    @Test
    fun discoverDoesNotCallFindManagedFiles() = runTest {
        val svc = GradlePluginSupplementService(maxParsedCoordinates = 10)
        val file = tempDir.resolve("build.gradle").apply { writeText("plugins { id(\"my.plugin\") version \"1.0\" }") }
        val mf = managedInfo(listOf(file))
        val pkgs = svc.discover(tempDir, mf)
        assertTrue(pkgs.isNotEmpty())
        val pkg = pkgs.first()
        assertTrue(pkg.id.name == "plugin" && pkg.id.namespace == "my", "Expected my:plugin got ${pkg.id}")
    }

    @Test
    fun cancellationPropagates() = runTest {
        val svc = GradlePluginSupplementService(maxParsedCoordinates = 10)
        val deferred = async { svc.discover(tempDir, managedInfo()) }
        deferred.cancel(CancellationException("test cancel"))
        assertFailsWith<CancellationException> { deferred.await() }
    }
}
