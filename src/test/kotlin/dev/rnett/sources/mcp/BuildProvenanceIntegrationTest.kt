package dev.rnett.sources.mcp

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.analyzer.PackageManager
import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.DependencyGraph
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.RootDependencyIndex
import org.ossreviewtoolkit.model.VcsInfo
import org.ossreviewtoolkit.model.config.RepositoryConfiguration
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Always-on (unconditional) build-dependency discovery integration harness. */
class BuildProvenanceIntegrationTest {

    @TempDir
    lateinit var tempDir: Path

    private fun makePkg(name: String, type: String = "Maven") = Package(id = Identifier(type, "com.example", name, "1.0.0"), declaredLicenses = emptySet(), description = "desc", homepageUrl = "", binaryArtifact = RemoteArtifact.EMPTY, sourceArtifact = RemoteArtifact.EMPTY, vcs = VcsInfo.EMPTY)

    private fun makeResult(vararg pkgs: Package): AnalyzerResult {
        val pkgIds = pkgs.map { it.id }
        return AnalyzerResult(
            projects = emptySet(),
            packages = pkgs.toSet(),
            dependencyGraphs = mapOf(
                "Maven" to DependencyGraph(
                    packages = pkgIds,
                    scopes = mapOf(
                        DependencyGraph.qualifyScope(Identifier("Maven", "com.example", "root", "1.0"), "compile") to pkgIds.indices.map { RootDependencyIndex(root = it, fragment = 0) }
                    ),
                    nodes = pkgIds.mapIndexed { i, _ -> org.ossreviewtoolkit.model.DependencyGraphNode(pkg = i, fragment = 0) },
                    edges = emptySet()
                )
            )
        )
    }

    private fun gradleManagedInfo(): Analyzer.ManagedFileInfo {
        val pm = mockk<PackageManager>()
        every { pm.descriptor.id } returns "Gradle"
        return Analyzer.ManagedFileInfo(
            absoluteProjectPath = tempDir.toFile(),
            managedFiles = mapOf(pm to listOf(tempDir.resolve("build.gradle").toFile())),
            repositoryConfiguration = RepositoryConfiguration(),
        )
    }

    private fun nonGradleManagedInfo(): Analyzer.ManagedFileInfo {
        val pm = mockk<PackageManager>()
        every { pm.descriptor.id } returns "NPM"
        return Analyzer.ManagedFileInfo(
            absoluteProjectPath = tempDir.toFile(),
            managedFiles = mapOf(pm to emptyList<java.io.File>()),
            repositoryConfiguration = RepositoryConfiguration(),
        )
    }

    @Test
    fun gradleDetectedPopulatesSupplementaryScope() = runTest {
        val primary = makePkg("primary-lib")
        val result = makeResult(primary)
        val mf = gradleManagedInfo()
        val analyzer = mockk<DependencyAnalyzer>()
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mf)
        every { analyzer.computeDepHash(any<Path>(), any()) } returns "hash1"
        val downloader = mockk<DependencySourcesDownloader>(relaxed = true) { coEvery { downloadSources(any(), any()) } returns tempDir.resolve("cas").also { it.createDirectories(); it.resolve("f").writeText("") } }
        val env = SourcesMcpEnvironment(tempDir.resolve("home1"))
        val resolver = mockk<GradleBuildEnvironmentResolver>()
        coEvery { resolver.resolve(any()) } returns BuildEnvironmentResult.Success(
            listOf(toPackageFromCoordinate("org.jetbrains.kotlin:kotlin-stdlib:1.9.22")!!)
        )
        val svc = SourcesViewService(
            analyzer,
            downloader,
            env,
            gradleSupplementService = GradlePluginSupplementService(resolver = resolver),
        )
        val projectDir = tempDir.resolve("proj1").also { it.createDirectories() }
        val view = svc.sync(projectDir)
        assertTrue(view.manifest.hasSupplementary)
        assertTrue(view.manifest.dependencies.any { it.isSupplementary })
        assertEquals(null, view.warning)
    }

    @Test
    fun gradleFailureDegradesToWarningNotError() = runTest {
        val primary = makePkg("primary-lib")
        val result = makeResult(primary)
        val mf = gradleManagedInfo()
        val analyzer = mockk<DependencyAnalyzer>()
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mf)
        every { analyzer.computeDepHash(any<Path>(), any()) } returns "hash2"
        val downloader = mockk<DependencySourcesDownloader>(relaxed = true) { coEvery { downloadSources(any(), any()) } returns tempDir.resolve("cas2").also { it.createDirectories(); it.resolve("f").writeText("") } }
        val env = SourcesMcpEnvironment(tempDir.resolve("home2"))
        val resolver = mockk<GradleBuildEnvironmentResolver>()
        coEvery { resolver.resolve(any()) } returns BuildEnvironmentResult.Failure(
            BuildEnvironmentFailureReason.TIMEOUT,
            "Gradle buildEnvironment timed out",
        )
        val svc = SourcesViewService(
            analyzer,
            downloader,
            env,
            gradleSupplementService = GradlePluginSupplementService(resolver = resolver),
        )
        val projectDir = tempDir.resolve("proj2").also { it.createDirectories() }
        val view = svc.sync(projectDir)
        assertFalse(view.manifest.hasSupplementary)
        assertTrue(view.manifest.dependencies.none { it.isSupplementary })
        assertNotNull(view.warning)
        assertTrue(view.warning!!.startsWith("Warning: Gradle build dependencies unavailable"))
        // Gap 8: the warning carries the reason token and is free of absolute paths.
        assertTrue(view.warning!!.contains("(TIMEOUT)"))
        assertTrue(view.warning!!.contains("Gradle buildEnvironment timed out"))
        val projectRootText = projectDir.toAbsolutePath().normalize().toString()
        assertFalse(view.warning!!.contains(projectRootText))
    }

    @Test
    fun nonGradleProjectProducesNoScopeAndNoWarning() = runTest {
        val primary = makePkg("primary-lib")
        val result = makeResult(primary)
        val mf = nonGradleManagedInfo()
        val analyzer = mockk<DependencyAnalyzer>()
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mf)
        every { analyzer.computeDepHash(any<Path>(), any()) } returns "hash3"
        val downloader = mockk<DependencySourcesDownloader>(relaxed = true) { coEvery { downloadSources(any(), any()) } returns tempDir.resolve("cas3").also { it.createDirectories(); it.resolve("f").writeText("") } }
        val env = SourcesMcpEnvironment(tempDir.resolve("home3"))
        val resolver = mockk<GradleBuildEnvironmentResolver>()
        coEvery { resolver.resolve(any()) } returns BuildEnvironmentResult.Success(emptyList())
        val svc = SourcesViewService(
            analyzer,
            downloader,
            env,
            gradleSupplementService = GradlePluginSupplementService(resolver = resolver),
        )
        val projectDir = tempDir.resolve("proj3").also { it.createDirectories() }
        val view = svc.sync(projectDir)
        assertFalse(view.manifest.hasSupplementary)
        assertEquals(null, view.warning)
        assertEquals(1, view.manifest.dependencies.size)
    }

    @Test
    fun syntheticScopeFilteringExactMatch() = runTest {
        val filter = ScopeFilterService()
        assertTrue(filter.matchesScopeFilter("build:gradlePlugins", "build:gradlePlugins"))
        assertFalse(filter.matchesScopeFilter("build:gradlePlugins", "gradlePlugins"))
    }

    @Test
    fun syntheticScopeTaggingUnderFiltering() = runTest {
        val primary = makePkg("primary-lib")
        val result = makeResult(primary)
        val mf = gradleManagedInfo()
        val analyzer = mockk<DependencyAnalyzer>()
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mf)
        every { analyzer.computeDepHash(any<Path>(), any()) } returns "hash-syn"
        val downloader = mockk<DependencySourcesDownloader>(relaxed = true) {
            coEvery { downloadSources(any(), any()) } returns tempDir.resolve("cas-syn").also {
                it.createDirectories(); it.resolve("f").writeText("")
            }
        }
        val env = SourcesMcpEnvironment(tempDir.resolve("home-syn"))
        val gradlePkg = toPackageFromCoordinate("org.jetbrains.kotlin:kotlin-stdlib:1.9.22")!!
        val mavenPkg = Package(
            id = Identifier("Maven", "io.maven.extension", "extension", "3.0.0"),
            declaredLicenses = emptySet(), description = "desc", homepageUrl = "",
            binaryArtifact = RemoteArtifact.EMPTY, sourceArtifact = RemoteArtifact.EMPTY, vcs = VcsInfo.EMPTY,
        )
        val resolver = mockk<GradleBuildEnvironmentResolver>()
        coEvery { resolver.resolve(any()) } returns BuildEnvironmentResult.Success(listOf(gradlePkg))
        val mavenService = mockk<MavenBuildPluginService>()
        coEvery { mavenService.discover(any(), any()) } returns listOf(mavenPkg)
        val svc = SourcesViewService(
            analyzer,
            downloader,
            env,
            gradleSupplementService = GradlePluginSupplementService(resolver = resolver),
            mavenSupplementService = mavenService,
        )
        val projectDir = tempDir.resolve("proj-syn").also { it.createDirectories() }

        val gradleOnly = svc.sync(projectDir, scopes = setOf(ScopeFilterService.GRADLE_PLUGINS_SCOPE))
        assertTrue(gradleOnly.manifest.dependencies.any { it.id == "Maven:org.jetbrains.kotlin:kotlin-stdlib:1.9.22" })
        assertFalse(gradleOnly.manifest.dependencies.any { it.name == "extension" }, "Maven package must be filtered out")

        val mavenOnly = svc.sync(projectDir, scopes = setOf(ScopeFilterService.MAVEN_EXTENSIONS_SCOPE))
        assertTrue(mavenOnly.manifest.dependencies.any { it.name == "extension" })
        assertFalse(mavenOnly.manifest.dependencies.any { it.name == "kotlin-stdlib" }, "Gradle package must be filtered out")
    }
}
