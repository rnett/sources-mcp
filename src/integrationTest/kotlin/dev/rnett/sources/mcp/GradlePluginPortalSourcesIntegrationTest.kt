package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.normalization.ExtractionFlatteningStep
import dev.rnett.sources.mcp.normalization.PipelineNormalizationService
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlin.test.assertTrue

/**
 * `gradle-versions-plugin` 0.54.0 has no sources jar on Maven Central, only on the Plugin Portal, which serves it
 * behind a `303` redirect. Its sources showing up proves the Portal URL is used and the redirect followed.
 */
@Tag("full-path-coverage")
class GradlePluginPortalSourcesIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun portalOnlyPluginSourcesAreFetched() = runTest(timeout = 5.minutes) {
        // canonical preflight egress probe at TEST ENTRY — first line, NOT inside helper (#18/#21/#25)
        val egressProbeSuccess = if (!isToolAvailable("curl", listOf("--version"))) {
            false
        } else withContext(Dispatchers.IO) {
            val proc = ProcessBuilder("curl", "--max-time", "5", "-sI", "https://plugins.gradle.org/m2/").start()
            try {
                if (!proc.waitFor(6, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                    false
                } else proc.exitValue() == 0
            } catch (e: CancellationException) {
                proc.destroyForcibly()
                throw e
            } catch (_: Exception) {
                try { proc.destroyForcibly() } catch (_: Exception) {}
                false
            }
        }
        Assumptions.assumeTrue(egressProbeSuccess, "Plugin Portal egress gated")

        val projectRoot = tempDir.resolve("portal-plugin").createDirectories()
        projectRoot.resolve("settings.gradle").writeText("rootProject.name = 'portal-plugin'\n")
        projectRoot.resolve("build.gradle").writeText(
            "plugins {\n    id 'java'\n    id 'com.github.ben-manes.versions' version '0.54.0' apply false\n}\nrepositories { mavenCentral() }\n"
        )
        copyGradleWrapper(projectRoot)

        val env = SourcesMcpEnvironment(homeDir.resolve("home-portal"))
        val service = SourcesViewService(
            dependencyAnalyzer = DependencyAnalyzer(DependencyCacheService(env)),
            downloader = DependencySourcesDownloader(env = env, normalizationPipeline = PipelineNormalizationService(ExtractionFlatteningStep())),
            env = env,
        )
        val view = service.sync(projectRoot, scopes = setOf(ScopeFilterService.GRADLE_PLUGINS_SCOPE))
        val manifest = view.manifest

        assertTrue(manifest.failedDependencies.none { it.id.contains("gradle-versions-plugin") }, "plugin must not fail: ${manifest.failedDependencies}")
        val plugin = manifest.dependencies.singleOrNull {
            it.namespace == "com.github.ben-manes" && it.name == "gradle-versions-plugin" && it.version == "0.54.0"
        }
        assertTrue(plugin != null && plugin.isSupplementary, "plugin should be in the build:gradlePlugins view: ${manifest.dependencies.map { it.id }} warning=${view.warning}")
        val hasSource = Files.walk(env.casDir.resolve(plugin.casKey)).use { s -> s.anyMatch { it.extension == "kt" || it.extension == "groovy" } }
        assertTrue(hasSource, "the plugin's CAS entry should hold its source files")
    }

    /**
     * The fixture needs a wrapper so `buildEnvironment` runs; Gradle runs tests from the repository root. Only this
     * OS's script is copied: with both present the resolver picks `gradlew`, which Windows can't spawn.
     */
    private fun copyGradleWrapper(projectRoot: Path) {
        val repoRoot = Path.of(System.getProperty("user.dir"))
        val script = if (System.getProperty("os.name").startsWith("Windows")) "gradlew.bat" else "gradlew"
        Files.copy(repoRoot.resolve(script), projectRoot.resolve(script), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
        val wrapperDir = repoRoot.resolve("gradle/wrapper")
        val target = projectRoot.resolve("gradle/wrapper").createDirectories()
        Files.list(wrapperDir).use { files ->
            files.forEach { Files.copy(it, target.resolve(it.fileName.toString()), StandardCopyOption.REPLACE_EXISTING) }
        }
    }
}
