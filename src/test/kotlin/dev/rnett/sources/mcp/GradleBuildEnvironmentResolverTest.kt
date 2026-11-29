package dev.rnett.sources.mcp

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.VcsInfo
import org.ossreviewtoolkit.model.utils.toPurl
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Path
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deterministic coverage for [GradleBuildEnvironmentResolver] orchestration, the real subprocess
 * run strategy, and [GradleExecutableResolver]. No real subprocess or network is used: the run
 * strategy and process factory are injected fakes.
 */
class GradleBuildEnvironmentResolverTest {

    @TempDir
    lateinit var tempDir: Path

    /** Fake run strategy returning a canned [RunOutcome], optionally throwing. */
    private class StubRunStrategy(
        var result: RunOutcome = RunOutcome.Output(""),
        var throwable: Throwable? = null,
    ) : GradleRunStrategy {
        var invoked = false
        var lastExecutable: Path? = null
        var lastProjectRoot: Path? = null
        var lastTimeoutMs: Long = -1
        var lastOffline: Boolean = false
        var lastMaxOutputBytes: Int = -1

        override suspend fun run(
            executable: Path?,
            projectRoot: Path,
            timeoutMs: Long,
            offline: Boolean,
            maxOutputBytes: Int,
        ): RunOutcome {
            invoked = true
            lastExecutable = executable
            lastProjectRoot = projectRoot
            lastTimeoutMs = timeoutMs
            lastOffline = offline
            lastMaxOutputBytes = maxOutputBytes
            throwable?.let { throw it }
            return result
        }
    }

    /**
     * A fake [Process] whose output goes through a bounded pipe written by its own thread. Like a
     * real process, it cannot finish until its output has been read, and then exits with [exitCode].
     */
    private class PipeBackedProcess(output: ByteArray, private val exitCode: Int) : Process() {
        private val sink = PipedOutputStream()
        private val source = PipedInputStream(sink, PIPE_BYTES)
        private val writer = Thread {
            try {
                sink.use { it.write(output) }
            } catch (_: IOException) {
                // The reader closed the pipe (process destroyed).
            }
        }.apply { isDaemon = true; start() }

        @Volatile
        var destroyed = false

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getInputStream(): InputStream = source
        override fun getErrorStream(): InputStream = InputStream.nullInputStream()

        override fun waitFor(): Int {
            writer.join()
            return exitCode
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            writer.join(unit.toMillis(timeout).coerceAtLeast(1))
            return !writer.isAlive
        }

        override fun exitValue(): Int {
            if (writer.isAlive) throw IllegalThreadStateException("process has not exited")
            return exitCode
        }

        override fun destroy() {
            destroyed = true
            source.close()
        }

        override fun destroyForcibly(): Process {
            destroy()
            return this
        }

        companion object {
            const val PIPE_BYTES = 64 * 1024
        }
    }

    // ---- Gap 1a: path-guard orchestration -----------------------------------------------

    @Test
    fun uncRootIsRejectedBeforeAnyRun() = runTest {
        val strategy = StubRunStrategy()
        val resolver = GradleBuildEnvironmentResolver(runStrategy = strategy)
        val unc = Path.of("//server/share/project")

        val result = resolver.resolve(unc)

        assertTrue(result is BuildEnvironmentResult.Failure)
        assertEquals(BuildEnvironmentFailureReason.PARSE, result.reason)
        assertFalse(strategy.invoked, "run() must not be invoked for a UNC root")
    }

    @Test
    fun overLongRootIsRejectedBeforeAnyRun() = runTest {
        val strategy = StubRunStrategy()
        val resolver = GradleBuildEnvironmentResolver(runStrategy = strategy)
        val longRoot = Path.of("C:" + "\\".repeat(0) + "/" + "a".repeat(300))

        val result = resolver.resolve(longRoot)

        assertTrue(result is BuildEnvironmentResult.Failure)
        assertEquals(BuildEnvironmentFailureReason.PARSE, result.reason)
        assertFalse(strategy.invoked, "run() must not be invoked for an over-long root")
    }

    // ---- Gap 1b: exception from run/parse maps to PARSE --------------------------------

    @Test
    fun thrownExceptionFromRunMapsToFailureParse() = runTest {
        val strategy = StubRunStrategy(throwable = IllegalStateException("boom"))
        val resolver = GradleBuildEnvironmentResolver(runStrategy = strategy)

        val result = resolver.resolve(tempDir)

        assertTrue(result is BuildEnvironmentResult.Failure)
        assertEquals(BuildEnvironmentFailureReason.PARSE, result.reason)
        assertEquals("Gradle build dependencies unavailable", result.sanitizedMessage)
    }

    // ---- Gap 1c: cancellation propagates from both resolve() and run() -----------------

    @Test
    fun cancellationFromRunStrategyPropagatesThroughResolve() = runTest {
        val strategy = StubRunStrategy(throwable = CancellationException("cancel-resolve"))
        val resolver = GradleBuildEnvironmentResolver(runStrategy = strategy)

        assertFailsWith<CancellationException> { resolver.resolve(tempDir) }
    }

    @Test
    fun cancellationFromProcessSpawnerPropagatesThroughRun() = runTest {
        val runner = ProcessGradleRunStrategy(spawner = { _, _, _ ->
            throw CancellationException("cancel-run")
        })

        assertFailsWith<CancellationException> {
            withContext(Dispatchers.IO) { runner.run(null, tempDir, 1_000L, offline = false, maxOutputBytes = 100) }
        }
    }

    // ---- Gap 1d: TIMEOUT vs NETWORK distinction ----------------------------------------

    @Test
    fun timeoutOutcomeMapsToFailureTimeout() = runTest {
        val strategy = StubRunStrategy(result = RunOutcome.Timeout)
        val resolver = GradleBuildEnvironmentResolver(runStrategy = strategy)

        val result = resolver.resolve(tempDir)

        assertTrue(result is BuildEnvironmentResult.Failure)
        assertEquals(BuildEnvironmentFailureReason.TIMEOUT, result.reason)
        assertTrue(strategy.invoked)
        assertEquals(false, strategy.lastOffline)
    }

    @Test
    fun failedOutcomeMapsToFailureNetwork() = runTest {
        val strategy = StubRunStrategy(result = RunOutcome.Failed)
        val resolver = GradleBuildEnvironmentResolver(runStrategy = strategy)

        val result = resolver.resolve(tempDir)

        assertTrue(result is BuildEnvironmentResult.Failure)
        assertEquals(BuildEnvironmentFailureReason.NETWORK, result.reason)
        assertTrue(strategy.invoked)
    }

    @Test
    fun offlineFlagIsThreadedThroughToRunStrategy() = runTest {
        val strategy = StubRunStrategy(result = RunOutcome.Output("+--- g:name:1.0\n"))
        val resolver = GradleBuildEnvironmentResolver(runStrategy = strategy, offline = true)

        resolver.resolve(tempDir)

        assertTrue(strategy.invoked)
        assertEquals(true, strategy.lastOffline, "offline must reach the run strategy")
    }

    // ---- Gap 2: subprocess safety (timeout + destroyForcibly, truncation, arg shape) ----

    @Test
    fun timeoutInvokesDestroyForciblyAndReturnsFailureTimeout() = runTest {
        val process = mockk<Process>()
        every { process.waitFor(any(), any()) } returns false // never completes
        var destroyed = false
        every { process.destroyForcibly() } answers { destroyed = true; null }
        every { process.inputStream } returns ByteArrayInputStream(ByteArray(0))
        // gradlew.bat runs Gradle as a child of cmd.exe; the child must be killed too.
        val child = mockk<ProcessHandle>()
        var childDestroyed = false
        every { child.destroyForcibly() } answers { childDestroyed = true; true }
        every { process.descendants() } answers { java.util.stream.Stream.of(child) }

        val resolver = GradleBuildEnvironmentResolver(
            runStrategy = ProcessGradleRunStrategy(spawner = { _, _, _ -> process }),
            timeoutMs = 1,
        )

        val result = resolver.resolve(tempDir)

        assertTrue(result is BuildEnvironmentResult.Failure)
        assertEquals(BuildEnvironmentFailureReason.TIMEOUT, result.reason)
        assertTrue(destroyed, "destroyForcibly must be invoked on timeout")
        assertTrue(childDestroyed, "child processes must be destroyed on timeout")
    }

    @Test
    fun subprocessOutputIsTruncatedToMaxOutputBytes() = runTest {
        val large = ByteArray(2048) { 'x'.code.toByte() }
        val process = mockk<Process>()
        every { process.waitFor(any(), any()) } returns true
        every { process.inputStream } returns ByteArrayInputStream(large)
        every { process.destroyForcibly() } returns null
        every { process.exitValue() } returns 0

        val runner = ProcessGradleRunStrategy(spawner = { _, _, _ -> process })

        val outcome = withContext(Dispatchers.IO) {
            runner.run(null, tempDir, 1_000_000L, offline = false, maxOutputBytes = 100)
        }

        assertTrue(outcome is RunOutcome.Output)
        assertEquals("x".repeat(100), outcome.text, "output must be truncated to maxOutputBytes")
    }

    @Test
    fun outputLargerThanThePipeIsReadWhileTheProcessRuns() = runTest {
        // The fake process only exits once all its output has been consumed, like a real process
        // blocked writing to a full pipe. Reading only after waitFor would time out here.
        val process = PipeBackedProcess(output = ByteArray(16 * PipeBackedProcess.PIPE_BYTES) { 'x'.code.toByte() }, exitCode = 0)
        val runner = ProcessGradleRunStrategy(spawner = { _, _, _ -> process })

        val outcome = withContext(Dispatchers.IO) {
            runner.run(null, tempDir, 30_000L, offline = false, maxOutputBytes = 1024)
        }

        assertTrue(outcome is RunOutcome.Output, "large output must not stall the process: $outcome")
        assertEquals("x".repeat(1024), outcome.text, "output beyond maxOutputBytes is discarded")
        assertFalse(process.destroyed, "a process that exits normally is not destroyed")
    }

    @Test
    fun nonZeroExitIsAFailureEvenWithParsableOutput() = runTest {
        val process = PipeBackedProcess(output = "+--- g:name:1.0\n".toByteArray(), exitCode = 1)
        val resolver = GradleBuildEnvironmentResolver(
            runStrategy = ProcessGradleRunStrategy(spawner = { _, _, _ -> process }),
            timeoutMs = 30_000L,
        )

        val result = resolver.resolve(tempDir)

        assertTrue(result is BuildEnvironmentResult.Failure, "non-zero exit must not yield packages: $result")
        assertEquals(BuildEnvironmentFailureReason.NETWORK, result.reason)
    }

    @Test
    fun argShapeIncludesConsolePlainQuietAndOfflineWhenFlagSet() = runTest {
        val process = mockk<Process>()
        every { process.waitFor(any(), any()) } returns true
        every { process.inputStream } returns ByteArrayInputStream(ByteArray(0))
        every { process.destroyForcibly() } returns null
        every { process.exitValue() } returns 0

        val captured = mutableListOf<List<String>>()
        val runner = ProcessGradleRunStrategy(spawner = { command, _, _ ->
            captured.add(command)
            process
        })

        withContext(Dispatchers.IO) { runner.run(null, tempDir, 1_000L, offline = true, maxOutputBytes = 100) }
        withContext(Dispatchers.IO) { runner.run(null, tempDir, 1_000L, offline = false, maxOutputBytes = 100) }

        val offlineArgs = captured[0]
        val online = captured[1]
        assertTrue("buildEnvironment" in online)
        assertTrue("--console=plain" in online)
        assertTrue("--quiet" in online)
        assertFalse("--offline" in online)
        assertTrue("--offline" in offlineArgs, "--offline must be present when the offline flag is set")
    }

    // ---- Gap 4: authentic (non-mocked) success path via the fake run strategy ----------

    @Test
    fun authenticSuccessPathProducesMavenPackagesWithEmptyArtifacts() = runTest {
        val output = """
            +--- org.jetbrains.kotlin:kotlin-stdlib:1.9.22
            |    +--- org.jetbrains.kotlin:kotlin-stdlib:1.9.22
            +--- com.android.tools.build:gradle:7.4.2
        """.trimIndent()
        val strategy = StubRunStrategy(result = RunOutcome.Output(output))
        val resolver = GradleBuildEnvironmentResolver(runStrategy = strategy, maxCoordinates = 500)

        val result = resolver.resolve(tempDir)

        assertTrue(result is BuildEnvironmentResult.Success)
        val packages = result.packages
        // Duplicate kotlin-stdlib line is deduplicated by id.
        assertEquals(2, packages.size)
        val stdlib = packages.first { it.id.name == "kotlin-stdlib" }
        assertEquals("Maven", stdlib.id.type)
        assertEquals("org.jetbrains.kotlin", stdlib.id.namespace)
        assertEquals("1.9.22", stdlib.id.version)
        assertEquals("pkg:maven/org.jetbrains.kotlin/kotlin-stdlib@1.9.22", stdlib.id.toPurl())
        assertEquals(RemoteArtifact.EMPTY, stdlib.binaryArtifact)
        assertEquals("https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/1.9.22/kotlin-stdlib-1.9.22-sources.jar", stdlib.sourceArtifact.url)
        assertEquals(VcsInfo.EMPTY, stdlib.vcs)
    }

    @Test
    fun successPathAppliesDistinctThenTakeCap() = runTest {
        val output = (1..5).joinToString("\n") { "+--- com.example:lib$it:1.0.0" }
        val strategy = StubRunStrategy(result = RunOutcome.Output(output))
        val resolver = GradleBuildEnvironmentResolver(runStrategy = strategy, maxCoordinates = 3)

        val result = resolver.resolve(tempDir)

        assertTrue(result is BuildEnvironmentResult.Success)
        assertEquals(3, result.packages.size, "maxCoordinates cap must apply after distinctBy id")
        result.packages.forEachIndexed { index, pkg ->
            assertEquals("lib${index + 1}", pkg.id.name)
        }
    }

    @Test
    fun invalidCoordinatesAreDroppedByMapNotNull() = runTest {
        val resolver = GradleBuildEnvironmentResolver(
            runStrategy = StubRunStrategy(result = RunOutcome.Output("")),
            parseStrategy = object : BuildEnvironmentParseStrategy {
                override fun parse(output: String, maxCoordinates: Int): List<String> =
                    listOf("valid:coordinate:1.0", "group::version", "\\\\evil\\path:name:1.0")
            },
        )

        val result = resolver.resolve(tempDir)

        // Only the well-formed coordinate maps to a package; blank-segment and UNC ones are dropped.
        assertTrue(result is BuildEnvironmentResult.Success)
        assertEquals(1, result.packages.size)
        assertEquals("valid", result.packages.single().id.namespace)
    }

    // ---- Gap 6: executable resolution precedence --------------------------------------

    @Test
    fun findGradleExecutablePrefersShAndBatAndReturnsNullWhenNeitherExists() {
        val neither = tempDir.resolve("neither").also { Files.createDirectories(it) }
        assertNull(GradleExecutableResolver.findGradleExecutable(neither))

        val onlySh = tempDir.resolve("onlySh").also { Files.createDirectories(it); it.resolve("gradlew").writeText("") }
        assertEquals(onlySh.resolve("gradlew"), GradleExecutableResolver.findGradleExecutable(onlySh))

        val onlyBat = tempDir.resolve("onlyBat").also { Files.createDirectories(it); it.resolve("gradlew.bat").writeText("") }
        assertEquals(onlyBat.resolve("gradlew.bat"), GradleExecutableResolver.findGradleExecutable(onlyBat))

        val both = tempDir.resolve("both").also { dir ->
            Files.createDirectories(dir)
            dir.resolve("gradlew").writeText("")
            dir.resolve("gradlew.bat").writeText("")
        }
        assertEquals(both.resolve("gradlew"), GradleExecutableResolver.findGradleExecutable(both))
    }

    @Test
    fun findGradleExecutableIgnoresDirectories() {
        val dir = tempDir.resolve("dir").also { it.resolve("gradlew").also { p -> Files.createDirectories(p) } }
        assertNull(GradleExecutableResolver.findGradleExecutable(dir), "directories are not regular files")
    }

    // ---- Gap 9 helpers (also asserted here for completeness) ---------------------------

    @Test
    fun toPackageRejectsBlankSegmentsAndOverLongName() {
        assertNull(toPackageFromCoordinate("group::version"), "blank name must be rejected")
        assertNull(toPackageFromCoordinate("group:name:"), "blank version must be rejected")
        val longName = "n".repeat(600)
        assertNull(toPackageFromCoordinate("group:$longName:1.0"), "over-long name must be rejected")
        assertNull(toPackageFromCoordinate(":name:1.0"), "blank group must be rejected")
    }
}
