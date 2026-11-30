package dev.rnett.sources.mcp

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.analyzer.PackageManagerFactory
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class DependencyAnalyzerTest {

    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var testHomeDir: Path

    private val testEnv by lazy { SourcesMcpEnvironment(testHomeDir) }
    private val testCacheService by lazy { DependencyCacheService(testEnv) }
    private val analyzer by lazy { DependencyAnalyzer(testCacheService) }

    @Test
    fun testAnalyzeEmptyDirectory() {
        assertPathFreePreconditionFailure(
            projectRoot = tempDir,
            expectedMessage = "projectRoot contains no supported projects",
        )
    }

    @Test
    fun testSupportedPackageManagersEqualsAllMinusUnmanaged() {
        val expected = PackageManagerFactory.ALL.values.filter { it.descriptor.id != "Unmanaged" }.toSet()
        assertEquals(expected, supportedPackageManagers().toSet())
    }

    @Test
    fun testSupportedPackageManagersContainKeyEcosystems() {
        val ids = supportedPackageManagers().map { it.descriptor.id }
        listOf("GradleInspector", "NPM", "Maven", "Cargo", "GoMod", "PIP").forEach { expected ->
            assertTrue(expected in ids, "Expected package-manager factory '$expected' to be present")
        }
    }

    @Test
    fun testAnalyzeDirectoryWithOnlyNonManifestFilesRejected() {
        tempDir.resolve("README.txt").writeText("not a package-manager manifest")

        assertPathFreePreconditionFailure(
            projectRoot = tempDir,
            expectedMessage = "projectRoot contains no supported projects",
        )
    }

    @Test
    fun testSameDirectoryWithBuildGradleDetectsGradleProject() {
        tempDir.resolve("README.txt").writeText("not a package-manager manifest")
        tempDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'java'
            }
            repositories {
                mavenCentral()
            }
            dependencies {
                implementation 'org.apache.commons:commons-lang3:3.12.0'
            }
        """.trimIndent()
        )

        val result = analyzer.analyzeDependencies(tempDir)
        assertNotNull(result)
        assertNotNull(result.result.projects.find { it.id.type == "Gradle" })
    }

    @Test
    fun testAnalyzeNonExistentDirectory() {
        assertPathFreePreconditionFailure(
            projectRoot = tempDir.resolve("non-existent"),
            expectedMessage = "projectRoot does not exist",
        )
    }

    @Test
    fun testAnalyzeNonDirectory() {
        val file = tempDir.resolve("project.txt")
        file.writeText("not a directory")

        assertPathFreePreconditionFailure(
            projectRoot = file,
            expectedMessage = "projectRoot is not a directory",
        )
    }

    @Test
    fun testAnalyzeGradleProject() {
        tempDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'java'
            }
            repositories {
                mavenCentral()
            }
            dependencies {
                implementation 'org.apache.commons:commons-lang3:3.12.0'
            }
        """.trimIndent()
        )

        val result = analyzer.analyzeDependencies(tempDir)

        assertNotNull(result)
        val projects = result.result.projects
        assertNotNull(projects.find { it.id.type == "Gradle" })
    }

    @Test
    fun testAnalyzeNpmProject() {
        val project = testProject(tempDir.resolve("npm-project")) {
            npm {
                name("sample-npm-project")
                addDependency("lodash", "4.17.21")
            }
        }

        val result = analyzer.analyzeDependencies(project.root)

        assertNotNull(result)
        val projects = result.result.projects
        assertNotNull(projects.find { it.id.type == "NPM" })
    }

    @Test
    fun testCentralCaching() {
        tempDir.resolve("pom.xml").writeText(
            """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>dev.rnett</groupId>
                <artifactId>caching-test</artifactId>
                <version>1.0.0</version>
            </project>
        """.trimIndent()
        )

        // First run - should analyze
        val result1 = analyzer.analyzeDependencies(tempDir)
        assertNotNull(result1)

        // Second run - should hit cache
        val result2 = analyzer.analyzeDependencies(tempDir)
        assertNotNull(result2)

        // Compare relevant parts of the result to ensure it's effectively the same
        assertEquals(result1.result.projects.map { it.id }, result2.result.projects.map { it.id })

        // Modify file - should re-analyze
        tempDir.resolve("pom.xml").writeText(
            """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>dev.rnett</groupId>
                <artifactId>caching-test-modified</artifactId>
                <version>1.0.0</version>
            </project>
        """.trimIndent()
        )

        val result3 = analyzer.analyzeDependencies(tempDir)
        assertNotNull(result3)

        val projects1 = result1.result.projects
        val projects3 = result3.result.projects

        println("Projects 1: ${projects1.map { it.id }}")
        println("Projects 3: ${projects3.map { it.id }}")

        assert(projects1.map { it.id.name } != projects3.map { it.id.name })
    }

    @Test
    fun testComputeDepHashSameForSameFiles() {
        val projectDir = tempDir.resolve("hash-same")
        createPomProject(projectDir, "same-project")

        val hash1 = analyzer.computeDepHash(projectDir)
        val hash2 = analyzer.computeDepHash(projectDir)

        assertEquals(hash1, hash2)
    }

    @Test
    fun testComputeDepHashDifferentWhenFilesChange() {
        val projectDir = tempDir.resolve("hash-diff")
        createPomProject(projectDir, "diff-project")

        val hash1 = analyzer.computeDepHash(projectDir)

        projectDir.resolve("pom.xml").writeText(
            """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>dev.rnett</groupId>
                <artifactId>diff-project-modified</artifactId>
                <version>1.0.0</version>
            </project>
            """.trimIndent()
        )

        val hash2 = analyzer.computeDepHash(projectDir)

        assertNotEquals(hash1, hash2)
    }

    @Test
    fun testComputeDepHashWithEmptyManagedFiles() {
        val emptyDir = tempDir.resolve("empty-managed")
        emptyDir.toFile().mkdirs()

        val hash = analyzer.computeDepHash(emptyDir)

        val expectedEmptyHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        assertEquals(expectedEmptyHash, hash)
    }

    @Test
    fun testManagedFilesCacheEnforcesSizeBound() {
        val boundedAnalyzer = DependencyAnalyzer(testCacheService, managedFilesCacheMaxEntries = 3)

        repeat(5) { index ->
            val project = tempDir.resolve("bounded-$index")
            createPomProject(project, "bounded-$index")
            boundedAnalyzer.computeDepHash(project)
            assertTrue(boundedAnalyzer.managedFilesCacheSize() <= 3)
        }

        assertEquals(3, boundedAnalyzer.managedFilesCacheSize())
    }

    @Test
    fun testManagedFilesCacheEvictionIsTransparent() {
        val boundedAnalyzer = DependencyAnalyzer(testCacheService, managedFilesCacheMaxEntries = 1)
        val projectA = tempDir.resolve("eviction-a")
        val projectB = tempDir.resolve("eviction-b")
        createPomProject(projectA, "eviction-a")
        createPomProject(projectB, "eviction-b")

        val firstHash = boundedAnalyzer.computeDepHash(projectA)
        boundedAnalyzer.computeDepHash(projectB)
        val hashAfterEviction = boundedAnalyzer.computeDepHash(projectA)

        assertEquals(firstHash, hashAfterEviction)
        assertEquals(3, boundedAnalyzer.managedFilesResolutionCount())
        assertEquals(1, boundedAnalyzer.managedFilesCacheSize())
    }

    @Test
    fun testManagedFilesDiscoveryIsReusedWithinTtl() {
        val now = AtomicLong(0)
        val ttlAnalyzer = DependencyAnalyzer(
            testCacheService,
            managedFilesTtl = 10.seconds,
            nanoTimeSource = now::get,
        )
        val project = tempDir.resolve("within-ttl")
        createPomProject(project, "within-ttl")

        val initialHash = ttlAnalyzer.computeDepHash(project)
        project.resolve("build.gradle").writeText("plugins { id 'java' }")
        now.set(9.seconds.inWholeNanoseconds)
        val withinTtlHash = ttlAnalyzer.computeDepHash(project)

        assertEquals(initialHash, withinTtlHash)
        assertEquals(1, ttlAnalyzer.managedFilesResolutionCount())
    }

    @Test
    fun testManagedFilesDiscoveryRefreshesAfterTtl() {
        val now = AtomicLong(0)
        val ttlAnalyzer = DependencyAnalyzer(
            testCacheService,
            managedFilesTtl = 10.seconds,
            nanoTimeSource = now::get,
        )
        val project = tempDir.resolve("expired-ttl")
        createPomProject(project, "expired-ttl")

        val initialHash = ttlAnalyzer.computeDepHash(project)
        project.resolve("build.gradle").writeText("plugins { id 'java' }")
        now.set(11.seconds.inWholeNanoseconds)
        val refreshedHash = ttlAnalyzer.computeDepHash(project)

        assertNotEquals(initialHash, refreshedHash)
        assertEquals(2, ttlAnalyzer.managedFilesResolutionCount())
    }

    @Test
    fun testManagedFileContentChangesAreImmediateWithinTtl() {
        val now = AtomicLong(0)
        val ttlAnalyzer = DependencyAnalyzer(
            testCacheService,
            managedFilesTtl = 10.seconds,
            nanoTimeSource = now::get,
        )
        val project = tempDir.resolve("content-change")
        createPomProject(project, "content-before")

        val initialHash = ttlAnalyzer.computeDepHash(project)
        createPomProject(project, "content-after")
        now.set(1.seconds.inWholeNanoseconds)
        val changedHash = ttlAnalyzer.computeDepHash(project)

        assertNotEquals(initialHash, changedHash)
        assertEquals(1, ttlAnalyzer.managedFilesResolutionCount())
    }

    @Test
    fun testConcurrentManagedFilesMissesShareOneResolution() = runBlocking {
        val callers = 8
        val allAttempted = CountDownLatch(callers)
        val missEstablished = CountDownLatch(1)
        val allowResolution = CountDownLatch(1)
        val project = tempDir.resolve("concurrent-miss")
        createPomProject(project, "concurrent-miss")
        val gate = object : ManagedFilesCacheTestGate {
            override fun beforeProtocolLock(projectRoot: Path) {
                if (projectRoot == project) allAttempted.countDown()
            }

            override fun afterMissBeforeResolution(projectRoot: Path) {
                if (projectRoot == project) {
                    missEstablished.countDown()
                    check(allowResolution.await(10, TimeUnit.SECONDS))
                }
            }
        }
        val concurrentAnalyzer = DependencyAnalyzer(
            testCacheService,
            managedFilesCacheTestGate = gate,
        )
        val resolutionsBefore = concurrentAnalyzer.managedFilesResolutionCount()

        // IO, not Default: each caller blocks a thread on the analyzer's monitor until the gate opens,
        // and Default has only one thread per core, too few for every caller to attempt on small machines.
        val hashes = List(callers) {
            async(Dispatchers.IO) { concurrentAnalyzer.computeDepHash(project) }
        }
        assertTrue(missEstablished.await(10, TimeUnit.SECONDS))
        assertTrue(allAttempted.await(10, TimeUnit.SECONDS))
        allowResolution.countDown()
        val results = hashes.awaitAll()

        assertEquals(1, results.toSet().size)
        assertEquals(1, concurrentAnalyzer.managedFilesResolutionCount() - resolutionsBefore)
    }

    private fun assertPathFreePreconditionFailure(projectRoot: Path, expectedMessage: String) {
        val logger = LoggerFactory.getLogger(DependencyAnalyzer::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val failure = assertFailsWith<ProjectAnalysisException> {
                analyzer.analyzeDependencies(projectRoot)
            }

            assertEquals(expectedMessage, failure.message)
            assertTrue(failure.message?.contains(projectRoot.toAbsolutePath().normalize().toString()) == false)
            val warnings = appender.list.filter { it.level == Level.WARN }
            assertTrue(warnings.isNotEmpty())
            assertContains(warnings.joinToString("\n") { it.formattedMessage }, projectRoot.toString())
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }
    private fun createPomProject(dir: Path, artifactId: String) {
        dir.toFile().mkdirs()
        dir.resolve("pom.xml").writeText(
            """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>dev.rnett</groupId>
                <artifactId>$artifactId</artifactId>
                <version>1.0.0</version>
            </project>
            """.trimIndent()
        )
    }
}
