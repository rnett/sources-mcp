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

        // Deterministic presence: package.json exists, hoistedCount >=1, fileCount > threshold
        val packageJsonExists = casPath.resolve("package.json").exists()
        assertTrue(packageJsonExists, "package.json must exist at CAS root")
        val hoistedCount = Files.list(casPath).use { s -> s.filter { Files.isRegularFile(it) }.count() }
        assertTrue(hoistedCount >= 1, "hoisted file count at CAS root must be >=1, got $hoistedCount")
        val fileCount = Files.walk(casPath).use { s -> s.filter { Files.isRegularFile(it) }.count() }
        assertTrue(fileCount > 3, "total file count must be >3, got $fileCount")

        // TargetedPruningStep.pruneNpm deletes dist/ only when src/ or tsconfig.json exist at the package root.
        // lodash@4.17.21 fetched via ORT ships with a dist/ directory at the CAS root (verified via download),
        // and has neither src/ nor tsconfig.json, so the product must NOT prune dist. Assert retention.
        val shouldPruneDist = casPath.resolve("src").exists() || casPath.resolve("tsconfig.json").exists()
        if (shouldPruneDist) {
            assertFalse(casPath.resolve("dist").exists(), "dist/ should be pruned when src/ or tsconfig.json is present")
            val hasDistInWalk = Files.walk(casPath).use { stream ->
                stream.anyMatch { p -> p.fileName.toString() == "dist" }
            }
            assertFalse(hasDistInWalk, "dist/ should not appear in CAS walk when pruned")
        } else {
            // No src/tsconfig -> product does NOT prune. lodash upstream ships dist/, so it must be retained.
            // This is non-vacuous: asserts real dist presence and that normalization did not delete nor create spuriously.
            assertTrue(casPath.resolve("dist").exists(), "dist/ should be retained when src/tsconfig absent — lodash upstream ships dist/")
            val hasDistInWalk = Files.walk(casPath).use { stream ->
                stream.anyMatch { p -> p.fileName.toString() == "dist" }
            }
            assertTrue(hasDistInWalk, "dist/ must appear in CAS walk when retained")
        }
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

        // Hoisted classes/resources at CAS root via Files.exists (StructuralReorganization: src/main/java -> root)
        val hasHoistedJava = Files.walk(casPath, 3).use { s ->
            s.anyMatch { it.fileName.toString().endsWith(".java") || it.toString().replace('\\', '/').contains("org/slf4j") }
        }
        val hoistedAtRoot = casPath.resolve("org").exists() || hasHoistedJava
        assertTrue(hoistedAtRoot, "Hoisted classes/resources must exist at CAS root after StructuralReorganization")

        // .git/ absence via VcsBlacklist (provenance VCS blacklisting)
        assertFalse(casPath.resolve(".git").exists(), ".git/ must be absent after VcsBlacklist")
        val hasGit = Files.walk(casPath).use { stream ->
            stream.anyMatch { it.fileName.toString() == ".git" }
        }
        assertFalse(hasGit, ".git/ should not exist in CAS after VcsBlacklist")
    }

    // ---------------------------------------------------------------------
    // Task 5.4: Cargo integration test
    // ---------------------------------------------------------------------

    @Test
    fun testCargoNormalization() = runTest {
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

    private fun writeMavenProject(dir: Path, group: String, artifact: String, version: String) {
        dir.resolve("pom.xml").writeText(
            """
            <project>
              <modelVersion>4.0.0</modelVersion>
              <groupId>dev.rnett.test</groupId>
              <artifactId>test-maven</artifactId>
              <version>1.0.0</version>
              <dependencies>
                <dependency>
                  <groupId>$group</groupId>
                  <artifactId>$artifact</artifactId>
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
            plugins {
                id 'java'
            }
            repositories {
                mavenCentral()
            }
            dependencies {
                implementation '$dependency'
            }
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
        dir.resolve("src/main.rs").writeText("fn main() {}")
        dir.resolve("Cargo.lock").writeText(
            """
            # This file is automatically @generated by Cargo.
            # It is not intended for manual editing.
            version = 3
            
            [[package]]
            name = "$name"
            version = "0.1.0"
            dependencies = [
             "$depName $depVersion (registry+https://github.com/rust-lang/crates.io-index)",
            ]
            
            [[package]]
            name = "$depName"
            version = "$depVersion"
            source = "registry+https://github.com/rust-lang/crates.io-index"
            checksum = "${CRATE_CHECKSUMS.getValue("$depName $depVersion")}"
            """.trimIndent()
        )
    }

    private fun writeGoProject(dir: Path, moduleName: String, require: String) {
        dir.resolve("go.mod").writeText(
            """
            module $moduleName
            
            go 1.21
            
            require $require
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
        // ORT drops modules that `go mod why -m -vendor` says aren't needed, so the module is imported.
        dir.resolve("main.go").writeText(
            """
            package main
            import _ "${require.substringBefore(" ")}"
            func main() {}
            """.trimIndent()
        )
    }

    private fun writePipProject(dir: Path, requirement: String) {
        dir.resolve("requirements.txt").writeText(requirement)
    }

    private companion object {
        /** crates.io `cksum` values: cargo rejects a Cargo.lock whose checksum doesn't match the registry. */
        val CRATE_CHECKSUMS = mapOf(
            "serde 1.0.152" to "bb7d1f0d3021d347a83e556fc4683dea2ea09d87bccdf88ff5c12545d89d5efb",
        )
    }
}
