package dev.rnett.sources.mcp

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.VcsInfo
import org.ossreviewtoolkit.model.utils.toPurl
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Parser and package-mapping harness for the buildEnvironment-derived supplement (tasks 1/3). */
class GradlePluginSupplementServiceTest {

    @TempDir
    lateinit var tempDir: Path

    private val parser = RegexTreeParser()

    @Test
    fun parsesTreeLinesAndSelectsSubstitutions() {
        val output = """
            > Task :buildEnvironment
            classpath
            +--- org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.22
            |    +--- org.jetbrains.kotlin:kotlin-stdlib:1.9.22 -> 1.9.10
            |    +--- com.example:util:2.0.0 (*)
            +--- com.android.tools.build:gradle:7.4.2
            \--- org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.22 (c)
        """.trimIndent()
        val coords = parser.parse(output, maxCoordinates = 500)
        // Substitution `-> 1.9.10` is authoritative for kotlin-stdlib.
        assertTrue("org.jetbrains.kotlin:kotlin-stdlib:1.9.10" in coords, "expected selected version, got $coords")
        assertTrue("org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.22" in coords, "expected kotlin-gradle-plugin, got $coords")
        assertTrue("com.example:util:2.0.0" in coords, "expected transitive util, got $coords")
        assertTrue("com.android.tools.build:gradle:7.4.2" in coords)
    }

    @Test
    fun ignoresDownloadLogLinesAndConfigCacheWarnings() {
        val output = """
            Downloading https://repo.gradle.org/gradle/libs-releases/...
            Resolving dependencies of task `:buildEnvironment`
            A configuration error was found (config-cache)
            +--- org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.22
        """.trimIndent()
        val coords = parser.parse(output, maxCoordinates = 500)
        assertEquals(1, coords.size, "only the tree line should parse, got $coords")
        assertEquals("org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.22", coords.single())
    }

    @Test
    fun dedupsByGroupNameAndHonorsCap() {
        val output = (1..20).joinToString("\n") { "+--- com.example:lib$it:1.0.0" }
        val capped = parser.parse(output, maxCoordinates = 5)
        assertEquals(5, capped.size)
        val dup = "+--- com.example:lib:1.0.0\n+--- com.example:lib:2.0.0"
        assertEquals(1, parser.parse(dup, maxCoordinates = 500).size)
    }

    @Test
    fun emptyAndInvalidInputProduceNoCoordinates() {
        assertTrue(parser.parse("", maxCoordinates = 500).isEmpty())
        assertTrue(parser.parse("some random text without tree prefix", maxCoordinates = 500).isEmpty())
    }

    @Test
    fun toPackageMapsMavenCoordinate() {
        val pkg = toPackageFromCoordinate("org.jetbrains.kotlin:kotlin-stdlib:1.9.22")
        assertNotNull(pkg)
        assertEquals("Maven", pkg.id.type)
        assertEquals("org.jetbrains.kotlin", pkg.id.namespace)
        assertEquals("kotlin-stdlib", pkg.id.name)
        assertEquals("1.9.22", pkg.id.version)
        assertEquals("pkg:maven/org.jetbrains.kotlin/kotlin-stdlib@1.9.22", pkg.id.toPurl())
        assertEquals(RemoteArtifact.EMPTY, pkg.binaryArtifact)
        assertEquals("https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/1.9.22/kotlin-stdlib-1.9.22-sources.jar", pkg.sourceArtifact.url)
        assertEquals(VcsInfo.EMPTY, pkg.vcs)
    }

    @Test
    fun toPackageRejectsMalformedAndUnsafeCoordinates() {
        assertNull(toPackageFromCoordinate("group:only"))
        assertNull(toPackageFromCoordinate("group:name:ver:sion"))
        assertNull(toPackageFromCoordinate("\\\\evil\\path:name:1.0"))
        assertNull(toPackageFromCoordinate("group/with:slash:1.0"))
    }

    @Test
    fun toPackageRejectsBlankSegmentsAndOverLongName() {
        assertNull(toPackageFromCoordinate("group::version"), "blank name must be rejected")
        assertNull(toPackageFromCoordinate("group:name:"), "blank version must be rejected")
        val longName = "n".repeat(600)
        assertNull(toPackageFromCoordinate("group:$longName:1.0"), "over-long name must be rejected")
    }

    // ---- Gap 5: fallback-regex path ----------------------------------------------------

    @Test
    fun fallbackRegexScrapesPluginsAndClasspathToSuccess() = runTest {
        val project = tempDir.resolve("proj").also { it.createDirectories() }
        project.resolve("build.gradle").writeText(
            """
            plugins {
                id("org.springframework.boot") version "3.2.0"
                id("com.example:custom-plugin") version "2.1.0"
                id("com.fabricated.helper")
                kotlin("jvm") version "1.9.22"
            }
            buildscript {
                dependencies {
                    classpath "com.example:build-tools:1.5.0"
                }
            }
            """.trimIndent(),
        )
        val resolver = mockk<GradleBuildEnvironmentResolver>()
        coEvery { resolver.resolve(any()) } returns BuildEnvironmentResult.Failure(
            BuildEnvironmentFailureReason.NETWORK,
            "Gradle buildEnvironment failed",
        )
        val service = GradlePluginSupplementService(resolver = resolver, fallbackRegex = true)

        val result = service.resolve(project)

        assertTrue(result is BuildEnvironmentResult.Success)
        val byCoord = result.packages.associateBy { "${it.id.namespace}:${it.id.name}" }
        // Dotted plugin ids use last-dot inference: org.springframework.boot -> org.springframework:boot.
        assertEquals("org.springframework", byCoord.getValue("org.springframework:boot").id.namespace)
        assertEquals("3.2.0", byCoord.getValue("org.springframework:boot").id.version)
        assertEquals("com.example", byCoord.getValue("com.example:custom-plugin").id.namespace)
        assertEquals("2.1.0", byCoord.getValue("com.example:custom-plugin").id.version)
        // Empty-version plugin id gets the fabricated 1.0.0.
        assertEquals("com.fabricated", byCoord.getValue("com.fabricated:helper").id.namespace)
        assertEquals("1.0.0", byCoord.getValue("com.fabricated:helper").id.version)
        // kotlin(...) plugin maps to the kotlin-gradle-plugin artifact.
        assertEquals(
            "1.9.22",
            byCoord.getValue("org.jetbrains.kotlin:kotlin-gradle-plugin").id.version,
        )
        assertEquals("1.5.0", byCoord.getValue("com.example:build-tools").id.version)
    }

    @Test
    fun fallbackRegexEmptyScrapeDegradesToFailureParse() = runTest {
        val project = tempDir.resolve("empty").also { it.createDirectories() }
        project.resolve("build.gradle").writeText("// no plugins or classpath here")
        val resolver = mockk<GradleBuildEnvironmentResolver>()
        coEvery { resolver.resolve(any()) } returns BuildEnvironmentResult.Failure(
            BuildEnvironmentFailureReason.TIMEOUT,
            "Gradle buildEnvironment timed out",
        )
        val service = GradlePluginSupplementService(resolver = resolver, fallbackRegex = true)

        val result = service.resolve(project)

        assertTrue(result is BuildEnvironmentResult.Failure)
        assertEquals(BuildEnvironmentFailureReason.PARSE, result.reason)
        assertEquals("Gradle build dependencies unavailable", result.sanitizedMessage)
        // When fallback is disabled, a resolver Failure is returned unchanged.
        val noFallback = GradlePluginSupplementService(resolver = resolver, fallbackRegex = false)
        val passthrough = noFallback.resolve(project)
        assertTrue(passthrough is BuildEnvironmentResult.Failure)
        assertEquals(BuildEnvironmentFailureReason.TIMEOUT, passthrough.reason)
    }
}
