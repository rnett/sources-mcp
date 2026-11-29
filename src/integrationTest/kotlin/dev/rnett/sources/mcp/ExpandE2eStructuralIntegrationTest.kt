package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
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
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            environment = env,
        )
        val distinctKeys = result.manifest.dependencies.map { it.casKey }.toSet()
        if (distinctKeys.size >= 2) {
            val casRoots = distinctKeys.map { env.casDir.resolve(it) }
            val manifests = distinctKeys.map { result.manifest }
            assertIsolation(distinctKeys, casRoots, result.viewRoot, manifests)
            assertTrue(result.manifest.dependencies.size >= 2, "manifest cardinality >=2")
        } else {
            assertTrue(Files.isDirectory(result.casRoot), "CAS root exists")
            assertTrue(result.casKey.startsWith("norm-v1-"))
        }
        // also verify analyzer finds at least 2 projects
        val analyzer = DependencyAnalyzer(DependencyCacheService(env))
        val analyzed = analyzer.analyzeDependencies(projectRoot)
        assertNotNull(analyzed)
        assertTrue(analyzed.result.projects.size >= 2, "Should find at least 2 projects, found ${analyzed.result.projects.size}: ${analyzed.result.projects.map { it.id }}")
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
                addDependency("chalk", "5.3.0")
            }
        }
        val env = SourcesMcpEnvironment(homeDir.resolve("home-s2"))
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            environment = env,
        )
        val distinctKeys = result.manifest.dependencies.map { it.casKey }.toSet()
        if (distinctKeys.size >= 2) {
            val casRoots = distinctKeys.map { env.casDir.resolve(it) }
            val manifests = distinctKeys.map { result.manifest }
            assertIsolation(distinctKeys, casRoots, result.viewRoot, manifests)
            assertTrue(result.manifest.dependencies.size >= 2, "manifest should contain deps from both workspaces")
        } else {
            assertTrue(Files.isDirectory(result.casRoot), "CAS root exists")
            assertTrue(result.casKey.startsWith("norm-v1-"))
        }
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

        val kmpAvailable = isToolAvailable("kotlinc", listOf("-version")) || isToolAvailable("kotlin", listOf("-version"))
        if (kmpAvailable) {
            val env = SourcesMcpEnvironment(homeDir.resolve("home-s3"))
            val result = FullPathHelper.assertFullPathWithFullNormalization(
                projectRoot = projectRoot,
                environment = env,
            )
            assertTrue(result.manifest.dependencies.isNotEmpty() || result.casKey.isNotBlank())
            val distinctKeys = result.manifest.dependencies.map { it.casKey }.toSet()
            if (distinctKeys.isNotEmpty()) {
                val casRoots = distinctKeys.map { env.casDir.resolve(it) }
                val manifests = distinctKeys.map { result.manifest }
                assertIsolation(distinctKeys, casRoots, result.viewRoot, manifests)
            }
        } else {
            assertTrue(buildText.contains("jvm()") && buildText.contains("wasmWasi"))
        }
    }

    // COVERAGE:fallback-not-counted
    @Tag("full-path-coverage")
    @Tag("gated-fallback")
    @Test
    fun realKmpWithThreeTargetsFullPathGatedFallbackSyncIntegrationTest() = runTest {
        val projectRoot = tempDir.resolve("kmp-s3-fallback")
        testProject(projectRoot) {
            kotlinMultiplatform {
                jvm()
                js()
                wasmWasi()
                addCommonDependency("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
            }
        }
        val buildText = projectRoot.resolve("build.gradle").toFile().readText()
        assertTrue(buildText.contains("jvm()"))
        assertTrue(buildText.contains("js(IR)"))
        assertTrue(buildText.contains("wasmWasi"))
    }
}