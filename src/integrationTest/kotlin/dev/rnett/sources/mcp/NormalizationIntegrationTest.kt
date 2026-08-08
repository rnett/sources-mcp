package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.normalization.*
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end integration tests for the full 7-step normalization pipeline.
 *
 * Each test exercises the complete flow: project creation → ORT dependency analysis →
 * source download → normalization → CAS output verification.
 */
class NormalizationIntegrationTest {

    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var testHomeDir: Path

    private lateinit var testEnv: SourcesMcpEnvironment
    private lateinit var cacheService: DependencyCacheService
    private lateinit var analyzer: DependencyAnalyzer
    private lateinit var downloader: DependencySourcesDownloader

    @BeforeEach
    fun setup() {
        testEnv = SourcesMcpEnvironment(testHomeDir)
        cacheService = DependencyCacheService(testEnv)
        analyzer = DependencyAnalyzer(cacheService)
        downloader = DependencySourcesDownloader(
            env = testEnv,
            normalizationPipeline = PipelineNormalizationService(
                ExtractionFlatteningStep(),
                MonorepoIsolationStep(),
                GlobalPruningStep(),
                EcosystemDetectionStep(),
                VcsBlacklistStep(),
                TargetedPruningStep(),
                StructuralReorganizationStep(),
            ),
        )
    }

    // ---------------------------------------------------------------------
    // Task 5.1: NPM integration test
    // ---------------------------------------------------------------------

    @Test
    fun testNpmNormalization() = runTest {
        Assumptions.assumeTrue(npmToolchainAvailable(), "npm toolchain not available; skipping")
        val projectDir = tempDir.resolve("npm-project")
        projectDir.createDirectories()
        writeNpmProject(projectDir, "test-npm", "lodash" to "4.17.21")

        val result = analyzer.analyzeDependencies(projectDir)
        assertNotNull(result)
        assertTrue(result.result.packages.isNotEmpty(), "Should find NPM packages")

        val lodashPkg = result.result.packages.find { it.id.name == "lodash" }
            ?: throw IllegalStateException("lodash package not found. Found: ${result.result.packages.map { it.id.toCoordinates() }}")

        val casPath = downloader.downloadSources(lodashPkg)

        assertTrue(casPath.exists(), "Normalized CAS path should exist: $casPath")

        // Verify: wrapper directory stripped (no `package/` top-level)
        assertFalse(casPath.resolve("package").exists(), "Wrapper 'package/' directory should be absent after flattening")

        // Verify: node_modules/ absent (global pruning removes it)
        val hasNodeModules = Files.walk(casPath).use { stream ->
            stream.anyMatch { it.fileName.toString() == "node_modules" }
        }
        assertFalse(hasNodeModules, "node_modules/ should be pruned")

        // Verify: source files present
        val packageJsonExists = casPath.resolve("package.json").exists()
        assertTrue(packageJsonExists || hasSourceFiles(casPath), "Should contain source files or package.json")
    }

    // ---------------------------------------------------------------------
    // Task 5.2: Maven sources JAR integration test
    // ---------------------------------------------------------------------

    @Test
    fun testMavenNormalization() = runTest {
        val projectDir = tempDir.resolve("maven-project")
        projectDir.createDirectories()
        writeMavenProject(projectDir, "org.apache.commons", "commons-lang3", "3.12.0")

        val result = analyzer.analyzeDependencies(projectDir)
        assertNotNull(result)
        assertTrue(result.result.packages.isNotEmpty(), "Should find Maven packages")

        val lang3Pkg = result.result.packages.find { it.id.name == "commons-lang3" }
            ?: throw IllegalStateException("commons-lang3 not found. Found: ${result.result.packages.map { it.id.toCoordinates() }}")

        val casPath = downloader.downloadSources(lang3Pkg)

        assertTrue(casPath.exists(), "Normalized CAS path should exist: $casPath")

        // Verify: flat Java package layout — org/apache/commons/lang3/
        val hasFlatPackageLayout = Files.walk(casPath).use { stream ->
            stream.anyMatch { casPath.relativize(it).toString().replace('\\', '/').contains("org/apache/commons/lang3") }
        }
        assertTrue(hasFlatPackageLayout, "Should have flat Java package layout (e.g., org/apache/commons/lang3/)")

        // Verify: no build artifacts
        val hasBuildArtifacts = Files.walk(casPath).use { stream ->
            stream.anyMatch {
                val relPath = casPath.relativize(it).toString().replace('\\', '/')
                relPath.endsWith(".class") ||
                    relPath.contains("/build/") ||
                    relPath.contains("/target/")
            }
        }
        assertFalse(hasBuildArtifacts, "Should not contain build artifacts like .class files")
    }

    // ---------------------------------------------------------------------
    // Task 5.3: Gradle integration test
    // ---------------------------------------------------------------------

    @Test
    fun testGradleNormalization() = runTest {
        val projectDir = tempDir.resolve("gradle-project")
        projectDir.createDirectories()
        writeGradleProject(projectDir, "test-gradle", "org.slf4j:slf4j-api:1.7.32")

        val result = analyzer.analyzeDependencies(projectDir)
        assertNotNull(result)
        assertTrue(result.result.packages.isNotEmpty(), "Should find Gradle packages")

        val slf4jPkg = result.result.packages.find { it.id.name == "slf4j-api" }
            ?: throw IllegalStateException("slf4j-api not found. Found: ${result.result.packages.map { it.id.toCoordinates() }}")

        val casPath = downloader.downloadSources(slf4jPkg)

        assertTrue(casPath.exists(), "Normalized CAS path should exist: $casPath")

        // Verify: expected source structure after JVM structural reorganization
        val hasMetaInf = casPath.resolve("META-INF").exists() ||
                Files.walk(casPath).use { stream ->
                    stream.anyMatch { it.fileName.toString() == "META-INF" && it.isDirectory() }
                }
        assertTrue(hasMetaInf, "Should contain META-INF directory (JVM structure)")

        // Verify: no VCS directories
        val hasVcsDirs = Files.walk(casPath).use { stream ->
            stream.anyMatch { it.fileName.toString() in listOf(".git", ".hg", ".svn") }
        }
        assertFalse(hasVcsDirs, "Should not contain VCS directories after VCS blacklist step")
    }

    // ---------------------------------------------------------------------
    // Task 5.4: Cargo integration test
    // ---------------------------------------------------------------------

    @Test
    fun testCargoNormalization() = runTest {
        Assumptions.assumeTrue(cargoToolchainAvailable(), "Cargo toolchain not available; skipping")
        val projectDir = tempDir.resolve("cargo-project")
        projectDir.createDirectories()
        writeCargoProject(projectDir, "test-cargo", "serde" to "1.0.152")

        val result = analyzer.analyzeDependencies(projectDir)
        assertNotNull(result)
        assertTrue(result.result.packages.isNotEmpty(), "Should find Cargo packages")

        val serdePkg = result.result.packages.find { it.id.name == "serde" }
            ?: throw IllegalStateException("serde not found. Found: ${result.result.packages.map { it.id.toCoordinates() }}")

        val casPath = downloader.downloadSources(serdePkg)

        assertTrue(casPath.exists(), "Normalized CAS path should exist: $casPath")

        // Verify: crate wrapper stripped — Cargo.toml should be at root
        val cargoTomlAtRoot = casPath.resolve("Cargo.toml").exists()
        assertTrue(cargoTomlAtRoot, "Cargo.toml should be at root (wrapper stripped)")

        // Verify: target/ absent (global pruning removes build dirs)
        val hasTargetDir = Files.walk(casPath).use { stream ->
            stream.anyMatch { it.fileName.toString() == "target" && it.isDirectory() }
        }
        assertFalse(hasTargetDir, "target/ directory should be pruned")

        // Verify: valid Rust source layout
        val hasSourceFiles = Files.walk(casPath).use { stream ->
            stream.anyMatch { it.fileName.toString().endsWith(".rs") }
        }
        assertTrue(hasSourceFiles, "Should contain valid Rust source files (.rs)")
    }

    // ---------------------------------------------------------------------
    // Task 5.5: Go module integration test
    // Toolchain-gated happy path: skipped (assumption) when the `go` binary is absent,
    // asserts a resolved Go project when it is present.
    // ---------------------------------------------------------------------

    @Test
    fun testGoAnalysis() {
        Assumptions.assumeTrue(goToolchainAvailable(), "Go toolchain not available; skipping")
        val projectDir = tempDir.resolve("go-project")
        projectDir.createDirectories()
        writeGoProject(projectDir, "github.com/example/test", "github.com/pkg/errors v0.9.1")

        val result = analyzer.analyzeDependencies(projectDir)
        assertNotNull(result)
        assertTrue(result.result.projects.any { it.id.type == "GoMod" }, "Should find GoMod project")
        assertTrue(
            result.result.packages.any {
                it.id.name == "github.com/pkg/errors" && it.id.version == "0.9.1"
            },
            "Should resolve github.com/pkg/errors v0.9.1. Found packages: " +
                result.result.packages.joinToString { it.id.toCoordinates() }
        )
    }

    // ---------------------------------------------------------------------
    // Task 5.6: Python sdist integration test
    // Toolchain-gated happy path: skipped (assumption) when `python-inspector` is absent,
    // asserts a resolved PIP project when it is present.
    // ---------------------------------------------------------------------

    @Test
    fun testPythonAnalysis() {
        Assumptions.assumeTrue(pythonInspectorAvailable(), "python-inspector not available; skipping")
        val projectDir = tempDir.resolve("pip-project")
        projectDir.createDirectories()
        writePipProject(projectDir, "requests==2.31.0")

        val result = analyzer.analyzeDependencies(projectDir)
        assertNotNull(result)
        assertTrue(result.result.projects.any { it.id.type == "PIP" }, "Should find PIP project")
        assertTrue(
            result.result.packages.any { it.id.name == "requests" && it.id.version == "2.31.0" },
            "Should resolve requests==2.31.0"
        )
    }

    // ---------------------------------------------------------------------
    // Helper: project creation methods (mirroring ProjectFixture DSL)
    // ---------------------------------------------------------------------

    private fun writeNpmProject(dir: Path, name: String, dependency: Pair<String, String>) {
        val (depName, depVersion) = dependency
        dir.resolve("package.json").writeText(
            """
            {
              "name": "$name",
              "version": "1.0.0",
              "dependencies": {
                "$depName": "$depVersion"
              }
            }
            """.trimIndent()
        )
        dir.resolve("package-lock.json").writeText(
            """
            {
              "name": "$name",
              "version": "1.0.0",
              "lockfileVersion": 2,
              "requires": true,
              "packages": {
                "": {
                  "name": "$name",
                  "version": "1.0.0",
                  "dependencies": {
                    "$depName": "$depVersion"
                  }
                },
                "node_modules/$depName": {
                  "version": "$depVersion",
                  "resolved": "https://registry.npmjs.org/$depName/-/$depName-$depVersion.tgz"
                }
              },
              "dependencies": {
                "$depName": {
                  "version": "$depVersion",
                  "resolved": "https://registry.npmjs.org/$depName/-/$depName-$depVersion.tgz"
                }
              }
            }
            """.trimIndent()
        )
    }

    private fun writeMavenProject(dir: Path, groupId: String, artifactId: String, version: String) {
        dir.resolve("pom.xml").writeText(
            """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>$groupId</groupId>
                <artifactId>test-maven</artifactId>
                <version>1.0.0</version>
                <dependencies>
                    <dependency>
                        <groupId>$groupId</groupId>
                        <artifactId>$artifactId</artifactId>
                        <version>$version</version>
                    </dependency>
                </dependencies>
            </project>
            """.trimIndent()
        )
    }

    private fun writeGradleProject(dir: Path, name: String, dependency: String) {
        dir.resolve("settings.gradle").writeText("rootProject.name = '$name'")
        dir.resolve("build.gradle").writeText(
            """
            plugins { id 'java' }
            repositories { mavenCentral() }
            dependencies { implementation '$dependency' }
            """.trimIndent()
        )
    }

    private fun writeCargoProject(dir: Path, name: String, dependency: Pair<String, String>) {
        val (depName, depVersion) = dependency
        dir.resolve("Cargo.toml").writeText(
            """
            [package]
            name = "$name"
            version = "0.1.0"
            edition = "2021"

            [dependencies]
            $depName = "$depVersion"
            """.trimIndent()
        )
        dir.resolve("src").createDirectories()
        dir.resolve("src/lib.rs").writeText("// test lib")
        dir.resolve("Cargo.lock").writeText(
            """
            [[package]]
            name = "$name"
            version = "0.1.0"

            [[package]]
            name = "$depName"
            version = "$depVersion"
            """.trimIndent()
        )
    }

    private fun writeGoProject(dir: Path, moduleName: String, requireStatement: String) {
        // The require directive must use the block form (one entry per line); Go rejects a single-line
        // `require (module v1.2.3)` with "usage: require module/path v1.2.3".
        dir.resolve("go.mod").writeText(
            """
            module $moduleName

            go 1.21

            require (
                $requireStatement
            )
            """.trimIndent()
        )
        // ORT's GoMod manager analyzes with a clean GOPATH and `GOPROXY=direct`, and Go 1.16+ fails
        // `go list -m all` with "missing go.sum entry" without an in-sync go.sum.
        dir.resolve("go.sum").writeText(
            """
            github.com/pkg/errors v0.9.1 h1:FEBLx1zS214owpjy7qsBeixbURkuhQAwrK5UwLGTwt4=
            github.com/pkg/errors v0.9.1/go.mod h1:bwawxfHBFNV+L2hUp1rHADufV3IMtnDRdf1r5NINEl0=
            """.trimIndent()
        )
        // ORT's GoMod manager filters the module graph to the modules needed for vendoring via
        // `go mod why -m -vendor`: without any Go source file the required module "does not need to be vendored",
        // is removed from the graph, and never surfaces as a Package in the analyzer result. Importing it makes the
        // module vendorable so the graph (and the result's package set) keeps it. A blank import avoids
        // an unused-import error.
        val modulePath = requireStatement.substringBefore(' ').trim()
        dir.resolve("main.go").writeText(
            """
            package main

            import (
                _ "$modulePath"
            )

            func main() {
            }
            """.trimIndent()
        )
    }

    private fun writePipProject(dir: Path, requirement: String) {
        dir.resolve("requirements.txt").writeText(requirement)
    }

    // ---------------------------------------------------------------------
    // Utility helpers
    // ---------------------------------------------------------------------

    private fun hasSourceFiles(dir: Path): Boolean {
        return dir.isDirectory() && Files.walk(dir).use { stream ->
            stream.anyMatch { it.fileName.toString().endsWith(".js") ||
                    it.fileName.toString().endsWith(".ts") ||
                    it.fileName.toString().endsWith(".mjs") }
        }
    }
}
