package dev.rnett.sources.mcp

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ExpandE2eEcosystemIntegrationTest {
    @TempDir
    lateinit var tempDir: Path
    @TempDir
    lateinit var homeDir: Path

    @Test
    fun goFullPathDownloadAndCasNormalization() = runTest {
        val projectRoot = tempDir.resolve("go-fullpath")
        testProject(projectRoot) {
            go {
                moduleName("example.com/test")
                require("github.com/pkg/errors v0.9.1")
            }
        }
        FullPathHelper.assertFullPath(projectRoot, homeDir.resolve("home-go"), expectedProjectType = "GoMod")
    }

    @Test
    fun bundlerFullPath() = runTest {
        Assumptions.assumeTrue(bundlerAvailable(), "bundle not available; skipping")
        val projectRoot = tempDir.resolve("bundler-fullpath")
        testProject(projectRoot) {
            bundler {
                gem("rake", "13.0.6")
            }
        }
        FullPathHelper.assertFullPath(projectRoot, homeDir.resolve("home-bundler"))
    }

    @Test
    fun composerFullPath() = runTest {
        Assumptions.assumeTrue(composerAvailable(), "composer not available; skipping")
        val projectRoot = tempDir.resolve("composer-fullpath")
        testProject(projectRoot) {
            composer {
                require("psr/log", "^2.0")
            }
        }
        FullPathHelper.assertFullPath(projectRoot, homeDir.resolve("home-composer"))
    }

    @Test
    fun pubFullPath() = runTest {
        Assumptions.assumeTrue(dartAvailable(), "dart not available; skipping")
        val projectRoot = tempDir.resolve("pub-fullpath")
        testProject(projectRoot) {
            pub {
                dependency("collection", "any")
            }
        }
        FullPathHelper.assertFullPath(projectRoot, homeDir.resolve("home-pub"))
    }

    @Test
    fun sbtFullPath() = runTest {
        Assumptions.assumeTrue(sbtAvailable(), "sbt not available; skipping")
        val projectRoot = tempDir.resolve("sbt-fullpath")
        testProject(projectRoot) {
            sbt {
                libraryDependency("org.scala-lang:scala-library:2.13.12")
            }
        }
        FullPathHelper.assertFullPath(projectRoot, homeDir.resolve("home-sbt"))
    }

    @Test
    fun stackFullPath() = runTest {
        Assumptions.assumeTrue(stackAvailable(), "stack not available; skipping")
        val projectRoot = tempDir.resolve("stack-fullpath")
        testProject(projectRoot) {
            stack {}
        }
        FullPathHelper.assertFullPath(projectRoot, homeDir.resolve("home-stack"))
    }
}
