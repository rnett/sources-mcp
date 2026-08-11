package dev.rnett.sources.mcp

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.DependencyGraph
import org.ossreviewtoolkit.model.DependencyGraphNode
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.RootDependencyIndex
import org.ossreviewtoolkit.model.VcsInfo
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KmpHardeningIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `pair failure logs sanitized coordinates and leaves both artifacts linked`() = runTest {
        val common = makePackage("library")
        val platform = makePackage("library-jvm")
        val leakedPath = tempDir.resolve("private-cas-location").toAbsolutePath().toString()
        val calculator = FailingCalculator(IllegalStateException(leakedPath))
        val appender = attachViewServiceAppender()

        try {
            val view = syncArtifacts(
                projectRoot = tempDir.resolve("fail-open-project"),
                artifacts = mapOf(
                    common to mapOf("common/Common.kt" to "common source"),
                    platform to mapOf("jvm/Platform.kt" to "platform source"),
                ),
                calculator = calculator,
            )

            val commonView = view.sourcesDir.resolve("Maven/org.example/library/1.0.0/common/Common.kt")
            val platformView = view.sourcesDir.resolve("Maven/org.example/library-jvm/1.0.0/jvm/Platform.kt")
            assertTrue(commonView.exists(), "Fail-open must preserve the common artifact")
            assertTrue(platformView.exists(), "Fail-open must preserve the platform artifact")
            assertEquals("common source", commonView.readText())
            assertEquals("platform source", platformView.readText())
            assertTrue(view.manifest.dependencies.all { it.dedup == null })

            val warning = appender.list.single { it.formattedMessage.startsWith("Dedup calculation failed for pair") }
            assertContains(warning.formattedMessage, common.id.toCoordinates())
            assertContains(warning.formattedMessage, platform.id.toCoordinates())
            assertFalse(warning.formattedMessage.contains(leakedPath), "Client-visible warning data must not contain CAS paths")
        } finally {
            detachViewServiceAppender(appender)
        }
    }

    @Test
    fun `pair cancellation propagates instead of failing open`() = runTest {
        val cancellation = CancellationException("cancel KMP integration")
        val common = makePackage("library")
        val platform = makePackage("library-jvm")

        val thrown = assertFailsWith<CancellationException> {
            syncArtifacts(
                projectRoot = tempDir.resolve("cancellation-project"),
                artifacts = mapOf(
                    common to mapOf("common/Common.kt" to "common"),
                    platform to mapOf("jvm/Platform.kt" to "platform"),
                ),
                calculator = FailingCalculator(cancellation),
            )
        }

        assertEquals(cancellation.message, thrown.message)
    }

    @Test
    fun `single Maven dependency bypasses all KMP dedup processing`() = runTest {
        val dependency = makePackage("plain-library")
        val calculator = CountingCalculator()

        val view = syncArtifacts(
            projectRoot = tempDir.resolve("maven-project"),
            artifacts = mapOf(dependency to mapOf("src/Library.java" to "class Library {}")),
            calculator = calculator,
        )

        val source = view.sourcesDir.resolve("Maven/org.example/plain-library/1.0.0/src/Library.java")
        assertEquals(0, calculator.calls.get(), "The suffix gate must bypass the calculator for non-KMP packages")
        assertEquals("class Library {}", source.readText())
        assertEquals(listOf(dependency.id.toCoordinates()), view.manifest.dependencies.map { it.id })
        assertTrue(view.manifest.dependencies.single().dedup == null)
    }

    @Test
    fun `realistic JVM JS and Wasm KMP project deduplicates and suffixes every platform artifact`() = runTest {
        val project = createKmpProject(tempDir.resolve("kmp-project"))
        val buildScript = project.resolve("build.gradle").readText()
        assertContains(buildScript, "jvm()")
        assertContains(buildScript, "js(IR) { browser() }")
        assertContains(buildScript, "wasmWasi { nodejs() }")
        assertContains(buildScript, "commonMain")
        assertContains(buildScript, "jvmMain")
        assertContains(buildScript, "jsMain")
        assertContains(buildScript, "wasmWasiMain")

        val common = makePackage("library")
        val jvm = makePackage("library-jvm")
        val js = makePackage("library-js")
        val wasm = makePackage("library-wasm-wasi")
        val view = syncArtifacts(
            projectRoot = project,
            artifacts = mapOf(
                common to mapOf(
                    "src/Shared.kt" to "shared source",
                    "src/Actuals.kt" to "common declaration",
                ),
                jvm to platformFiles("JvmOnly.kt", "jvm implementation"),
                js to platformFiles("JsOnly.kt", "js implementation"),
                wasm to platformFiles("WasmOnly.kt", "wasm implementation"),
            ),
        )

        assertPlatformView(view, "library-jvm", "jvm", "JvmOnly.kt", "jvm implementation")
        assertPlatformView(view, "library-js", "js", "JsOnly.kt", "js implementation")
        assertPlatformView(view, "library-wasm-wasi", "wasm-wasi", "WasmOnly.kt", "wasm implementation")
        assertTrue(view.sourcesDir.resolve("Maven/org.example/library/1.0.0/src/Shared.kt").exists())
    }

    private fun createKmpProject(root: Path): Path {
        root.createDirectories()
        root.resolve("settings.gradle").writeText("rootProject.name = 'kmp-hardening-fixture'")
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform' version '1.9.22'
            }
            repositories {
                mavenCentral()
            }
            kotlin {
                jvm()
                js(IR) { browser() }
                wasmWasi { nodejs() }

                sourceSets {
                    commonMain.dependencies {
                        implementation 'org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1'
                    }
                    jvmMain.dependencies {
                        implementation 'org.slf4j:slf4j-api:2.0.13'
                    }
                    jsMain.dependencies {
                        implementation 'org.jetbrains.kotlinx:kotlinx-browser:0.3'
                    }
                    wasmWasiMain.dependencies {
                        implementation 'org.jetbrains.kotlinx:atomicfu:0.24.0'
                    }
                }
            }
            """.trimIndent(),
        )
        root.resolve("src/commonMain/kotlin/Common.kt").also { it.parent.createDirectories() }
            .writeText("expect fun platformName(): String")
        root.resolve("src/jvmMain/kotlin/Jvm.kt").also { it.parent.createDirectories() }
            .writeText("actual fun platformName() = \"jvm\"")
        root.resolve("src/jsMain/kotlin/Js.kt").also { it.parent.createDirectories() }
            .writeText("actual fun platformName() = \"js\"")
        root.resolve("src/wasmWasiMain/kotlin/Wasm.kt").also { it.parent.createDirectories() }
            .writeText("actual fun platformName() = \"wasm\"")
        return root
    }

    private fun platformFiles(uniqueName: String, actualContent: String): Map<String, String> = mapOf(
        "src/Shared.kt" to "shared source",
        "src/Actuals.kt" to actualContent,
        "src/$uniqueName" to uniqueName,
    )

    private fun assertPlatformView(
        view: SessionView,
        artifactName: String,
        platformLabel: String,
        uniqueName: String,
        actualContent: String,
    ) {
        val platformView = view.sourcesDir.resolve("Maven/org.example/$artifactName/1.0.0/src")
        assertFalse(platformView.resolve("Shared.kt").exists(), "$artifactName duplicate must be excluded")
        assertEquals(actualContent, platformView.resolve("Actuals.$platformLabel.kt").readText())
        assertEquals(uniqueName, platformView.resolve(uniqueName).readText())
        val metadata = view.manifest.dependencies.single { it.name == artifactName }.dedup
        assertEquals(setOf("src/Shared.kt"), metadata?.excludedFiles)
        assertEquals("src/Actuals.$platformLabel.kt", metadata?.renamedFiles?.get("src/Actuals.kt"))
    }

    private suspend fun syncArtifacts(
        projectRoot: Path,
        artifacts: Map<Package, Map<String, String>>,
        calculator: ContentDedupCalculator = ContentDedupCalculator(BoundedLruCache()),
    ): SessionView {
        projectRoot.createDirectories()
        val analyzer = mockk<DependencyAnalyzer>()
        val downloader = mockk<DependencySourcesDownloader>()
        val managedFiles = mockk<Analyzer.ManagedFileInfo>()
        every { managedFiles.managedFiles } returns emptyMap()
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(
            result = makeAnalyzerResult(*artifacts.keys.toTypedArray()),
            managedFiles = managedFiles,
        )
        every { analyzer.computeDepHash(projectRoot, managedFiles) } returns "hash-${projectRoot.fileName}"

        val env = SourcesMcpEnvironment(tempDir.resolve("home-${projectRoot.fileName}"))
        artifacts.forEach { (pkg, files) ->
            val casDir = env.casDir.resolve("${pkg.id.name}-cas").also { it.createDirectories() }
            files.forEach { (relativePath, content) ->
                casDir.resolve(relativePath).also { it.parent.createDirectories() }.writeText(content)
            }
            coEvery { downloader.downloadSources(pkg, forceRedownload = any()) } returns casDir
        }

        return SourcesViewService(
            dependencyAnalyzer = analyzer,
            downloader = downloader,
            env = env,
            contentDedupCalculator = calculator,
        ).sync(projectRoot)
    }

    private class FailingCalculator(
        private val failure: Exception,
    ) : ContentDedupCalculator(BoundedLruCache()) {
        override suspend fun calculate(
            common: ViewDependency,
            platform: ViewDependency,
            platformLabel: String,
            commonCasDir: Path,
            platformCasDir: Path,
        ): DedupResult = throw failure
    }

    private class CountingCalculator : ContentDedupCalculator(BoundedLruCache()) {
        val calls = AtomicInteger()

        override suspend fun calculate(
            common: ViewDependency,
            platform: ViewDependency,
            platformLabel: String,
            commonCasDir: Path,
            platformCasDir: Path,
        ): DedupResult {
            calls.incrementAndGet()
            return super.calculate(common, platform, platformLabel, commonCasDir, platformCasDir)
        }
    }

    private fun attachViewServiceAppender(): ListAppender<ILoggingEvent> {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        (LoggerFactory.getLogger(PlatformLinkService::class.java) as Logger).addAppender(appender)
        return appender
    }

    private fun detachViewServiceAppender(appender: ListAppender<ILoggingEvent>) {
        (LoggerFactory.getLogger(PlatformLinkService::class.java) as Logger).detachAppender(appender)
        appender.stop()
    }

    private fun makePackage(name: String): Package = Package(
        id = Identifier("Maven", "org.example", name, "1.0.0"),
        declaredLicenses = emptySet(),
        description = "KMP hardening fixture",
        homepageUrl = "https://example.org",
        binaryArtifact = RemoteArtifact.EMPTY,
        sourceArtifact = RemoteArtifact.EMPTY,
        vcs = VcsInfo.EMPTY,
    )

    private fun makeAnalyzerResult(vararg packages: Package): AnalyzerResult {
        val packageIds = packages.map { it.id }
        val projectId = Identifier("Maven", "org.example", "fixture", "1.0.0")
        val scope = DependencyGraph.qualifyScope(projectId, "compile")
        return AnalyzerResult(
            projects = emptySet(),
            packages = packages.toSet(),
            dependencyGraphs = mapOf(
                "Maven" to DependencyGraph(
                    packages = packageIds,
                    scopes = mapOf(
                        scope to packageIds.indices.map { RootDependencyIndex(root = it, fragment = 0) },
                    ),
                    nodes = packageIds.indices.map { DependencyGraphNode(pkg = it, fragment = 0) },
                    edges = emptySet(),
                ),
            ),
        )
    }
}
