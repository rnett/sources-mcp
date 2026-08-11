package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.normalization.ExtractionFlatteningStep
import dev.rnett.sources.mcp.normalization.PipelineNormalizationService
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ExpandE2eStructuralIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun multiModuleGradleIsolation() = runTest {
        val projectRoot = tempDir.resolve("multi-module-gradle-s1")
        testProject(projectRoot) {
            gradle {
                settings("rootProject.name = 'multi-module-root'")
                buildScript(
                    """
                    allprojects {
                        repositories { mavenCentral() }
                    }
                    """.trimIndent(),
                )
                addModule(
                    "app",
                    """
                    plugins { id 'java' }
                    dependencies { implementation 'org.slf4j:slf4j-api:1.7.32' }
                    """.trimIndent(),
                )
                addModule(
                    "lib",
                    """
                    plugins { id 'java' }
                    dependencies { implementation 'com.google.guava:guava:31.0.1-jre' }
                    """.trimIndent(),
                )
            }
        }
        val env = SourcesMcpEnvironment(homeDir.resolve("home-s1"))
        val analyzer = DependencyAnalyzer(DependencyCacheService(env))
        val result = analyzer.analyzeDependencies(projectRoot)
        assertNotNull(result)
        val projects = result.result.projects
        assertTrue(projects.size >= 2, "Should find at least 2 projects, found ${projects.size}: ${projects.map { it.id }}")
        val service = SourcesViewService(
            dependencyAnalyzer = DependencyAnalyzer(DependencyCacheService(env)),
            downloader = DependencySourcesDownloader(env = env, normalizationPipeline = PipelineNormalizationService(ExtractionFlatteningStep())),
            env = env,
        )
        val view = service.sync(projectRoot)
        assertTrue(view.manifest.dependencies.isNotEmpty(), "manifest should contain deps from both modules")
    }

    @Test
    fun npmWorkspacesIsolation() = runTest {
        val projectRoot = tempDir.resolve("npm-workspaces-s2")
        testProject(projectRoot) {
            npm {
                name("root")
                addWorkspace("packages/*")
            }
            npmSubproject("packages/pkg1") {
                name("pkg1")
                addDependency("lodash", "4.17.21")
            }
            npmSubproject("packages/pkg2") {
                name("pkg2")
                addDependency("lodash", "4.17.21")
            }
        }
        val env = SourcesMcpEnvironment(homeDir.resolve("home-s2"))
        val analyzer = DependencyAnalyzer(DependencyCacheService(env))
        val result = analyzer.analyzeDependencies(projectRoot)
        assertNotNull(result)
        val projects = result.result.projects
        assertTrue(projects.any { it.id.type == "NPM" && it.id.name == "pkg1" }, "Should detect pkg1, got ${projects.map { it.id }}")
        assertTrue(projects.any { it.id.type == "NPM" && it.id.name == "pkg2" }, "Should detect pkg2, got ${projects.map { it.id }}")
    }

    @Test
    fun realKmpWithThreeTargets() = runTest {
        val projectRoot = tempDir.resolve("kmp-s3")
        testProject(projectRoot) {
            kotlinMultiplatform {
                jvm()
                js()
                wasmWasi()
                addCommonDependency("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
            }
        }
        val buildText = projectRoot.resolve("build.gradle").toFile().readText()
        assertTrue(buildText.contains("jvm()"), "build.gradle must contain jvm()")
        assertTrue(buildText.contains("js(IR)"), "build.gradle must contain js(IR)")
        assertTrue(buildText.contains("wasmWasi"), "build.gradle must contain wasmWasi")
        val env = SourcesMcpEnvironment(homeDir.resolve("home-s3"))
        val analyzer = DependencyAnalyzer(DependencyCacheService(env))
        val result = analyzer.analyzeDependencies(projectRoot)
        assertNotNull(result)
        assertTrue(result.result.projects.isNotEmpty(), "Should find Gradle project for KMP")
        assertTrue(result.result.projects.any { it.id.type == "Gradle" }, "Should find Gradle project for KMP")
    }
}
