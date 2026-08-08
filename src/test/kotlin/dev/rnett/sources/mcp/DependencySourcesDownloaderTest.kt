package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.normalization.ExtractionFlatteningStep
import dev.rnett.sources.mcp.normalization.NormalizationContext
import dev.rnett.sources.mcp.normalization.NormalizationStep
import dev.rnett.sources.mcp.normalization.PipelineNormalizationService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.ossreviewtoolkit.downloader.DownloadException
import org.ossreviewtoolkit.downloader.Downloader
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.VcsInfo
import org.ossreviewtoolkit.model.VcsType
import org.ossreviewtoolkit.model.utils.toPurl
import java.io.File
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DependencySourcesDownloaderTest {

    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var testHomeDir: Path

    private lateinit var testEnv: SourcesMcpEnvironment
    private lateinit var analyzer: DependencyAnalyzer
    private lateinit var downloader: DependencySourcesDownloader

    @BeforeEach
    fun setup() {
        testEnv = SourcesMcpEnvironment(testHomeDir)
        analyzer = DependencyAnalyzer(DependencyCacheService(testEnv))
        downloader = DependencySourcesDownloader(
            env = testEnv,
            normalizationPipeline = PipelineNormalizationService(ExtractionFlatteningStep()),
        )
    }

    @Test
    fun testDownloadNpmSources() = runTest {
        val projectDir = tempDir.resolve("npm-project")
        testProject(projectDir) {
            npm {
                name("test-npm")
                addDependency("lodash", "4.17.21")
            }
        }

        val ortResult = analyzer.analyzeDependencies(projectDir)
        println("Packages found: ${ortResult.result.packages.map { it.id.toCoordinates() }}")

        val lodashPkg = ortResult.result.packages.find { it.id.name == "lodash" }
            ?: throw IllegalStateException("lodash package not found. Found: ${ortResult.result.packages.map { it.id.toCoordinates() }}. Analyzer result issues: ${ortResult.result.issues}")

        val casPath = downloader.downloadSources(lodashPkg)

        assertTrue(casPath.exists(), "CAS path should exist: $casPath")
        assertTrue(casPath.resolve("package.json").exists(), "Extracted sources should contain package.json")
    }

    @Test
    fun testDownloadMavenSources() = runTest {
        val projectDir = tempDir.resolve("maven-project")
        testProject(projectDir) {
            maven {
                pom(
                    """
                    <project>
                        <modelVersion>4.0.0</modelVersion>
                        <groupId>dev.rnett</groupId>
                        <artifactId>test-maven</artifactId>
                        <version>1.0.0</version>
                        <dependencies>
                            <dependency>
                                <groupId>org.apache.commons</groupId>
                                <artifactId>commons-lang3</artifactId>
                                <version>3.12.0</version>
                            </dependency>
                        </dependencies>
                    </project>
                """.trimIndent()
                )
            }
        }

        val ortResult = analyzer.analyzeDependencies(projectDir)
        println("Packages found (Maven): ${ortResult.result.packages.map { it.id.toCoordinates() }}")
        val lang3Pkg = ortResult.result.packages.find { it.id.name == "commons-lang3" }
            ?: throw IllegalStateException("commons-lang3 package not found. Found: ${ortResult.result.packages.map { it.id.toCoordinates() }}. Analyzer result issues: ${ortResult.result.issues}")

        val casPath = downloader.downloadSources(lang3Pkg)

        assertTrue(casPath.exists(), "CAS path should exist: $casPath")
        // Maven source artifacts usually contain the source files and the pom.xml
        assertTrue(casPath.resolve("pom.xml").exists() || casPath.resolve("META-INF").exists(), "Extracted sources should contain pom.xml or META-INF")
    }

    @Test
    fun testDownloadGradleSources() = runTest {
        val projectDir = tempDir.resolve("gradle-project")
        testProject(projectDir) {
            gradle {
                buildScript(
                    """
                    plugins { id 'java' }
                    repositories { mavenCentral() }
                    dependencies { implementation 'org.slf4j:slf4j-api:1.7.32' }
                """.trimIndent()
                )
            }
        }

        val ortResult = analyzer.analyzeDependencies(projectDir)
        val slf4jPkg = ortResult.result.packages.find { it.id.name == "slf4j-api" }
            ?: throw IllegalStateException("slf4j-api package not found")

        val casPath = downloader.downloadSources(slf4jPkg)

        assertTrue(casPath.exists(), "CAS path should exist: $casPath")
        assertTrue(casPath.resolve("META-INF").exists(), "Extracted sources should contain META-INF")
    }

    @Test
    fun testDownloadCargoSources() = runTest {
        val projectDir = tempDir.resolve("cargo-project")
        testProject(projectDir) {
            cargo {
                name("test-cargo")
                addDependency("serde", "1.0.152")
            }
        }

        val ortResult = analyzer.analyzeDependencies(projectDir)
        val serdePkg = ortResult.result.packages.find { it.id.name == "serde" }
            ?: throw IllegalStateException("serde package not found")

        val casPath = downloader.downloadSources(serdePkg)

        assertTrue(casPath.exists(), "CAS path should exist: $casPath")
        assertTrue(casPath.resolve("Cargo.toml").exists(), "Extracted sources should contain Cargo.toml")
    }

    @Test
    fun testConcurrentDownloads() = runTest {
        val projectDir = tempDir.resolve("stress-project")
        testProject(projectDir) {
            npm {
                name("stress-npm")
                addDependency("lodash", "4.17.21")
            }
        }

        val ortResult = analyzer.analyzeDependencies(projectDir)
        val lodashPkg = ortResult.result.packages.find { it.id.name == "lodash" }
            ?: throw IllegalStateException("lodash package not found in stress test. Found: ${ortResult.result.packages.map { it.id.toCoordinates() }}")

        val concurrency = 10
        val casPaths = (1..concurrency).map {
            async(Dispatchers.IO) {
                downloader.downloadSources(lodashPkg)
            }
        }.awaitAll()

        val firstPath = casPaths.first()
        assertTrue(casPaths.all { it == firstPath }, "All concurrent requests should return the same CAS path")
        assertTrue(firstPath.exists())
    }

    @Test
    fun testNormalizedCasKeyIncludesPipelineVersion() {
        assertEquals("norm-v1-sha256-example", downloader.getNormalizedCasKey("sha256-example"))
    }

    @Test
    fun testExistingRawEntryIsNormalizedAndCommitted() = runTest {
        val pkg = packageWithoutArtifacts("normalize-once")
        val rawKey = rawCasKey(pkg)
        val rawEntry = testEnv.casDir.resolve(rawKey)
        rawEntry.resolve("package").createDirectories()
        rawEntry.resolve("package/package.json").writeText("{}")

        val normalizingDownloader = DependencySourcesDownloader(
            env = testEnv,
            normalizationPipeline = PipelineNormalizationService(ExtractionFlatteningStep()),
        )
        val result = normalizingDownloader.downloadSources(pkg)

        assertEquals(testEnv.casDir.resolve(normalizingDownloader.getNormalizedCasKey(rawKey)), result)
        assertTrue(result.resolve("package.json").exists(), "normalized entry should flatten the extraction wrapper")
        assertTrue(rawEntry.resolve("package/package.json").exists(), "normalization must not mutate the raw CAS entry")
    }

    @Test
    fun testConcurrentNormalizationRunsPipelineOnce() = runTest {
        val pkg = packageWithoutArtifacts("concurrent-normalization")
        val rawKey = rawCasKey(pkg)
        val rawEntry = testEnv.casDir.resolve(rawKey)
        rawEntry.createDirectories()
        rawEntry.resolve("source.kt").writeText("class Source")
        val applications = AtomicInteger()
        val countingStep = object : NormalizationStep {
            override val name = "Counting step"

            override suspend fun appliesTo(context: NormalizationContext) = true

            override suspend fun apply(context: NormalizationContext): NormalizationContext {
                applications.incrementAndGet()
                delay(50)
                return context
            }
        }
        val normalizingDownloader = DependencySourcesDownloader(
            env = testEnv,
            normalizationPipeline = PipelineNormalizationService(countingStep),
        )

        val paths = (1..8).map {
            async(Dispatchers.IO) { normalizingDownloader.downloadSources(pkg) }
        }.awaitAll()

        assertTrue(paths.all { it == paths.first() }, "concurrent normalization should publish one CAS path")
        assertEquals(1, applications.get(), "the normalized-key lock should run the pipeline only once")
    }

    @Test
    fun testForceRedownloadInvalidatesRawAndNormalizedEntries() = runTest {
        val pkg = packageWithoutArtifacts("forced-refresh")
        val rawKey = rawCasKey(pkg)
        val rawEntry = testEnv.casDir.resolve(rawKey)
        rawEntry.createDirectories()
        rawEntry.resolve("stale-raw.txt").writeText("stale")

        val normalizedEntry = testEnv.casDir.resolve(downloader.getNormalizedCasKey(rawKey))
        normalizedEntry.createDirectories()
        normalizedEntry.resolve("stale-normalized.txt").writeText("stale")

        val applications = AtomicInteger()
        val countingStep = object : NormalizationStep {
            override val name = "Counting step"

            override suspend fun appliesTo(context: NormalizationContext) = true

            override suspend fun apply(context: NormalizationContext): NormalizationContext {
                applications.incrementAndGet()
                return context
            }
        }
        val ortDownloader = mockk<Downloader>()
        every { ortDownloader.download(pkg, any()) } answers {
            secondArg<File>().resolve("fresh-source.txt").writeText("fresh")
            mockk()
        }
        val refreshingDownloader = DependencySourcesDownloader(
            env = testEnv,
            normalizationPipeline = PipelineNormalizationService(countingStep),
            downloader = ortDownloader,
        )

        val result = refreshingDownloader.downloadSources(pkg, forceRedownload = true)

        assertEquals(1, applications.get(), "forced refresh should rerun the normalization pipeline")
        assertTrue(result.resolve("fresh-source.txt").exists(), "normalized entry should contain fresh source bytes")
        assertTrue(rawEntry.resolve("fresh-source.txt").exists(), "raw entry should be replaced during forced refresh")
        assertFalse(result.resolve("stale-normalized.txt").exists(), "stale normalized content should be removed")
        assertFalse(rawEntry.resolve("stale-raw.txt").exists(), "stale raw content should be removed")
        verify(exactly = 1) { ortDownloader.download(pkg, any()) }
    }

    @Test
    fun classifyNoVcsAsNoSourceAvailable() {
        val id = Identifier("NPM", "", "lodash", "4.17.21")
        val exception = DownloadException(
            "Download failed for '${id.toCoordinates()}'."
        ).also { it.addSuppressed(DownloadException("No VCS URL provided for ${id.toCoordinates()}")) }

        assertEquals(DependencyFailureReason.NO_SOURCE_AVAILABLE, classifyDownloadException(exception))
    }

    @Test
    fun classifyNoSourceArtifactAsNoSourceAvailable() {
        val id = Identifier("NPM", "", "lodash", "4.17.21")
        val exception = DownloadException(
            "Download failed for '${id.toCoordinates()}'."
        ).also { it.addSuppressed(DownloadException("No source artifact URL provided for ${id.toCoordinates()}")) }

        assertEquals(DependencyFailureReason.NO_SOURCE_AVAILABLE, classifyDownloadException(exception))
    }

    @Test
    fun classifyRewordedNoSourceMessageAsNoSourceAvailable() {
        // ORT may reword these messages; matching must tolerate that.
        val id = Identifier("NPM", "", "lodash", "4.17.21")
        val exception = DownloadException(
            "Download failed for '${id.toCoordinates()}'."
        ).also { it.addSuppressed(DownloadException("The package does not provide a VCS URL for ${id.toCoordinates()}")) }

        assertEquals(DependencyFailureReason.NO_SOURCE_AVAILABLE, classifyDownloadException(exception))
    }

    @Test
    fun classifyGenericDownloadFailureAsFailed() {
        val id = Identifier("NPM", "", "lodash", "4.17.21")
        val exception = DownloadException(
            "Download failed for '${id.toCoordinates()}'."
        ).also { it.addSuppressed(DownloadException("Connection refused")) }

        assertEquals(DependencyFailureReason.DOWNLOAD_FAILED, classifyDownloadException(exception))
    }

    @Test
    fun testVcsSubdirectoryIsIncludedInRawCasKey() {
        val rootPackage = packageWithVcsPath("")
        val nestedPackage = packageWithVcsPath("modules/library")

        assertTrue(
            downloader.getCasKey(rootPackage) != downloader.getCasKey(nestedPackage),
            "VCS references with different subdirectories must use different raw CAS keys",
        )
    }

    private fun packageWithoutArtifacts(name: String) = Package(
        id = Identifier("NPM", "", name, "1.0.0"),
        declaredLicenses = emptySet(),
        description = "Test package",
        homepageUrl = "https://example.com",
        binaryArtifact = RemoteArtifact.EMPTY,
        sourceArtifact = RemoteArtifact.EMPTY,
        vcs = VcsInfo.EMPTY,
    )

    private fun packageWithVcsPath(path: String): Package {
        val vcsInfo = VcsInfo(
            type = VcsType.GIT,
            url = "https://example.com/repository.git",
            revision = "0123456789abcdef",
            path = path,
        )
        return packageWithoutArtifacts("vcs-package").copy(
            vcs = vcsInfo,
            vcsProcessed = vcsInfo,
        )
    }
    private fun rawCasKey(pkg: Package): String =
        "purl-" + pkg.id.toPurl().replace(Regex("[^a-zA-Z0-9]"), "_")
}
