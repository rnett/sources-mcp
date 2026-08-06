package dev.rnett.sources.mcp

import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.createDirectories
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * The process-level env var is read once per JVM fork. Per-test isolation is achieved via unique fixture
 * subdirectories, not env var mutation.
 */
@OptIn(ExperimentalMcpApi::class, ExperimentalPathApi::class)
class SourcesMcpServerProtocolIntegrationTest {
    private val env by lazy { SourcesMcpEnvironment.fromEnv() }

    @TempDir
    lateinit var fixtureRoot: Path

    private lateinit var projectDir: Path

    @BeforeEach
    fun createProject() {
        projectDir = fixtureRoot.resolve("project")
        createNpmProject(projectDir, "sources-mcp-protocol-test", "lodash" to "4.17.21")
    }

    @AfterEach
    fun deleteProject() {
        projectDir.deleteRecursively()
    }

    @Test
    fun listsRegisteredTools() = runTest(timeout = 2.minutes) {
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            val tools = fixture.client.listTools().tools
            val toolNames = tools.map { it.name }.toSet()

            assertTrue("sync_dependencies" in toolNames)
            assertTrue("check_dependencies" in toolNames)
            assertTrue("read_dependency_sources" in toolNames)
            val readTool = tools.single { it.name == "read_dependency_sources" }
            val annotations = assertNotNull(readTool.annotations)
            assertEquals(false, annotations.readOnlyHint)
            assertEquals(true, annotations.destructiveHint)
            assertEquals(false, annotations.idempotentHint)
            assertEquals(true, annotations.openWorldHint)
            val description = assertNotNull(readTool.description)
            listOf("cache miss", "ORT analysis", "downloads sources to CAS", "session-view directories", "updates caches", "FULL_REFRESH", "re-analysis", "re-download", "new view generation").forEach {
                assertContains(description, it)
            }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun checkDependenciesReturnsRenderedMarkdown() = runTest(timeout = 2.minutes) {
        val fixture = McpServerFixture(SourcesMcpServer(env))
        val expectedHash = DependencyAnalyzer(DependencyCacheService(env)).computeDepHash(projectDir)
        try {
            fixture.connect()

            val result = fixture.client.callTool(
                name = "check_dependencies",
                arguments = mapOf("projectRoot" to projectDir.toString()),
            )
            val markdown = result.markdown()
            val fields = markdown.renderedFields()

            assertFalse(result.isError == true)
            assertContains(markdown, "## Dependencies Check")
            assertEquals("false", fields["viewExists"])
            assertEquals("false", fields["fresh"])
            assertEquals("N/A", fields["age"])
            assertEquals("N/A", fields["depHash"])
            assertEquals(expectedHash, fields["currentDepHash"])
            assertEquals("N/A", fields["dependencyCount"])
            assertEquals("N/A", fields["scopes"])
        } finally {
            fixture.close()
        }
    }

    @Test
    fun checkDependenciesWithScopesReturnsNoViewForUnsyncedScope() = runTest(timeout = 2.minutes) {
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            val result = fixture.client.callTool(
                name = "check_dependencies",
                arguments = mapOf(
                    "projectRoot" to projectDir.toString(),
                    "scopes" to listOf("devDependencies"),
                ),
            )
            val markdown = result.markdown()
            val fields = markdown.renderedFields()

            assertFalse(result.isError == true, "an unknown scope name must not be an error")
            assertContains(markdown, "## Dependencies Check")
            assertEquals("false", fields["viewExists"])
            assertEquals("false", fields["fresh"])
            assertEquals("N/A", fields["age"])
            assertEquals("N/A", fields["depHash"])
            assertEquals("N/A", fields["dependencyCount"])
            assertEquals("N/A", fields["scopes"])
            assertEquals(
                "Hint: No view synced for scopes [devDependencies]; call sync_dependencies with the same scopes first.",
                markdown.lineSequence().last { it.isNotEmpty() },
            )
        } finally {
            fixture.close()
        }
    }

    @Test
    fun checkDependenciesWithScopesMatchesSyncedScopedView() = runTest(timeout = 2.minutes) {
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            val syncResult = fixture.client.callTool(
                name = "sync_dependencies",
                arguments = mapOf(
                    "projectRoot" to projectDir.toString(),
                    "scopes" to listOf("dependencies"),
                ),
            )
            assertFalse(syncResult.isError == true, "sync_dependencies should succeed for the scoped view")

            val result = fixture.client.callTool(
                name = "check_dependencies",
                arguments = mapOf(
                    "projectRoot" to projectDir.toString(),
                    "scopes" to listOf("dependencies"),
                ),
            )
            val markdown = result.markdown()
            val fields = markdown.renderedFields()

            assertFalse(result.isError == true)
            assertEquals("true", fields["viewExists"])
            assertEquals("dependencies", fields["scopes"])
            assertNotNull(fields["depHash"])
            assertNotNull(fields["currentDepHash"])
        } finally {
            fixture.close()
        }
    }

    @Test
    fun syncDependenciesReturnsRenderedMarkdownAndCreatesView() = runTest(timeout = 2.minutes) {
        val expectedDependencyCount = 1
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            val result = fixture.client.callTool(
                name = "sync_dependencies",
                arguments = mapOf("projectRoot" to projectDir.toString()),
            )
            val markdown = result.markdown()
            val fields = markdown.renderedFields()

            assertFalse(result.isError == true)
            assertContains(markdown, "## Dependencies Synced")
            val sessionId = assertNotNull(fields["sessionId"])
            assertNotNull(runCatching { UUID.fromString(sessionId) }.getOrNull(), "sessionId should be a UUID")
            assertEquals(expectedDependencyCount, fields["dependencyCount"]?.toInt(), markdown)

            val viewPath = assertNotNull(fields["viewPath"]).let(Path::of)
            val expectedViewPath = env.viewsDir.resolve(sessionId).resolve("sources").toAbsolutePath().normalize()
            assertTrue(viewPath.isAbsolute, "the rendered viewPath should be absolute")
            assertTrue(viewPath.exists(), "sync_dependencies should create the rendered viewPath")
            assertEquals(expectedViewPath, viewPath.toAbsolutePath().normalize())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun syncDependenciesReturnsPathFreeErrorForNonExistentRoot() = runTest(timeout = 2.minutes) {
        val missingRoot = fixtureRoot.resolve("missing-project").toAbsolutePath().normalize()
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            val result = fixture.client.callTool(
                name = "sync_dependencies",
                arguments = mapOf("projectRoot" to missingRoot.toString()),
            )
            val markdown = result.markdown()

            assertTrue(result.isError == true)
            assertEquals(
                "Error: projectRoot does not exist\n" +
                    "Hint: Check that the path exists on the machine running the server and points at the project root.",
                markdown,
            )
            assertEquals(
                "PROJECT_ROOT_NOT_FOUND",
                result.structuredContent?.get("errorCode")?.jsonPrimitive?.content,
            )
            assertFalse(markdown.contains(missingRoot.toString()))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun syncDependenciesReturnsPathFreeErrorForManifestlessDirectory() = runTest(timeout = 2.minutes) {
        val manifestlessRoot = fixtureRoot.resolve("manifestless-project").createDirectories()
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            val result = fixture.client.callTool(
                name = "sync_dependencies",
                arguments = mapOf("projectRoot" to manifestlessRoot.toString()),
            )

            assertTrue(result.isError == true)
            assertEquals(
                "Error: projectRoot contains no supported projects\n" +
                    "Hint: Ensure the directory contains a supported dependency manifest (e.g. build.gradle(.kts), " +
                    "pom.xml, package-lock.json, Cargo.lock) and retry.",
                result.markdown(),
            )
            assertEquals(
                "PROJECT_ROOT_NO_SUPPORTED_PROJECTS",
                result.structuredContent?.get("errorCode")?.jsonPrimitive?.content,
            )
        } finally {
            fixture.close()
        }
    }

    @Test
    fun syncDependenciesRejectsRelativeRoot() = runTest(timeout = 2.minutes) {
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            val result = fixture.client.callTool(
                name = "sync_dependencies",
                arguments = mapOf("projectRoot" to "relative-project"),
            )

            assertTrue(result.isError == true)
            assertEquals(
                "Error: projectRoot must be an absolute path\n" +
                    "Hint: Pass an absolute path for 'projectRoot', starting with '/' on Unix or a drive letter such " +
                    "as 'C:' on Windows, then retry.",
                result.markdown(),
            )
            assertEquals(
                "PROJECT_ROOT_NOT_ABSOLUTE",
                result.structuredContent?.get("errorCode")?.jsonPrimitive?.content,
            )
        } finally {
            fixture.close()
        }
    }
    @Test
    fun readDependencySourcesReturnsRenderedMarkdownAndCreatesView() = runTest(timeout = 2.minutes) {
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            val result = fixture.client.callTool(
                name = "read_dependency_sources",
                arguments = mapOf("projectRoot" to projectDir.toString()),
            )
            val markdown = result.markdown()
            val fields = markdown.renderedFields()

            assertFalse(result.isError == true)
            assertContains(markdown, "## Dependency Sources Ready")
            assertContains(markdown, "Search/index is unavailable")
            assertEquals("1", fields["dependencyCount"])
            assertEquals("(all)", fields["scopes"])
            assertNotNull(fields["createdAt"])
            assertNotNull(fields["depHash"])
            val sessionId = assertNotNull(fields["sessionId"])
            assertNotNull(runCatching { UUID.fromString(sessionId) }.getOrNull(), "sessionId should be a UUID")
            val sourcesRoot = assertNotNull(fields["sourcesRoot"]).let(Path::of)
            assertEquals(sourcesRoot, assertNotNull(fields["viewPath"]).let(Path::of))
            assertTrue(sourcesRoot.exists(), "read_dependency_sources should create the rendered sourcesRoot")
        } finally {
            fixture.close()
        }
    }

    @Test
    fun structuredErrorContentRoundTripsForEveryTool() = runTest(timeout = 2.minutes) {
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            listOf("sync_dependencies", "check_dependencies", "read_dependency_sources").forEach { toolName ->
                val result = fixture.client.callTool(
                    name = toolName,
                    arguments = mapOf("projectRoot" to "relative-project"),
                )

                assertTrue(result.isError == true)
                assertEquals(
                    "Error: projectRoot must be an absolute path\n" +
                        "Hint: Pass an absolute path for 'projectRoot', starting with '/' on Unix or a drive letter " +
                        "such as 'C:' on Windows, then retry.",
                    result.markdown(),
                )
                assertEquals("error", result.structuredContent?.get("status")?.jsonPrimitive?.content)
                assertEquals(
                    "PROJECT_ROOT_NOT_ABSOLUTE",
                    result.structuredContent?.get("errorCode")?.jsonPrimitive?.content,
                )
                assertEquals(
                    "projectRoot must be an absolute path",
                    result.structuredContent?.get("message")?.jsonPrimitive?.content,
                )
                assertEquals(
                    "Pass an absolute path for 'projectRoot', starting with '/' on Unix or a drive letter such " +
                        "as 'C:' on Windows, then retry.",
                    result.structuredContent?.get("hint")?.jsonPrimitive?.content,
                )
            }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun missingProjectRootReturnsBlankErrorWithStructuredPayloadForEveryTool() = runTest(timeout = 2.minutes) {
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            listOf("sync_dependencies", "check_dependencies", "read_dependency_sources").forEach { toolName ->
                val result = fixture.client.callTool(name = toolName, arguments = emptyMap())

                assertTrue(result.isError == true)
                assertEquals(
                    "Error: 'projectRoot' is required and must not be blank.\n" +
                        "Hint: Pass 'projectRoot' as a nonblank string containing an absolute local path.",
                    result.markdown(),
                )
                assertEquals("error", result.structuredContent?.get("status")?.jsonPrimitive?.content)
                assertEquals(
                    "PROJECT_ROOT_BLANK",
                    result.structuredContent?.get("errorCode")?.jsonPrimitive?.content,
                )
                assertEquals(
                    "'projectRoot' is required and must not be blank.",
                    result.structuredContent?.get("message")?.jsonPrimitive?.content,
                )
                assertEquals(
                    "Pass 'projectRoot' as a nonblank string containing an absolute local path.",
                    result.structuredContent?.get("hint")?.jsonPrimitive?.content,
                )
            }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun noArgumentsObjectReturnsNoArgumentsErrorWithStructuredPayloadForEveryTool() = runTest(timeout = 2.minutes) {
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            listOf("sync_dependencies", "check_dependencies", "read_dependency_sources").forEach { toolName ->
                val result = fixture.client.callTool(
                    CallToolRequest(CallToolRequestParams(name = toolName, arguments = null)),
                )

                assertTrue(result.isError == true)
                assertEquals(
                    "Error: No arguments provided.\n" +
                        "Hint: Call the tool again with a JSON arguments object that includes 'projectRoot'.",
                    result.markdown(),
                )
                assertEquals("error", result.structuredContent?.get("status")?.jsonPrimitive?.content)
                assertEquals("NO_ARGUMENTS", result.structuredContent?.get("errorCode")?.jsonPrimitive?.content)
                assertEquals("No arguments provided.", result.structuredContent?.get("message")?.jsonPrimitive?.content)
                assertEquals(
                    "Call the tool again with a JSON arguments object that includes 'projectRoot'.",
                    result.structuredContent?.get("hint")?.jsonPrimitive?.content,
                )
            }
        } finally {
            fixture.close()
        }
    }
    @Test
    fun stopBeforeConnectionIsSafe() = runTest(timeout = 2.minutes) {
        SourcesMcpServer(env).stop()
    }

    @Test
    fun initializationReportsBuildConfigVersion() = runTest(timeout = 2.minutes) {
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()

            assertEquals(buildConfigAppVersion(), fixture.client.serverVersion?.version)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun repeatedStopAfterActiveConnectionIsSafe() = runTest(timeout = 2.minutes) {
        val server = SourcesMcpServer(env)
        val fixture = McpServerFixture(server)
        try {
            fixture.connect()
            assertTrue(fixture.client.listTools().tools.isNotEmpty())
            fixture.client.close()

            server.stop()
            server.stop()
        } finally {
            server.stop()
        }
    }


    @Test
    fun concurrentConnectionsBuildServerOnce() = runTest(timeout = 2.minutes) {
        val constructionCount = AtomicInteger()
        val constructionStarted = CompletableDeferred<Unit>()
        val releaseConstruction = CompletableDeferred<Unit>()
        val server = object : SourcesMcpServer(env) {
            override suspend fun buildServer(): Server {
                constructionCount.incrementAndGet()
                constructionStarted.complete(Unit)
                releaseConstruction.await()
                return super.buildServer()
            }
        }
        val firstFixture = McpServerFixture(server)
        val secondFixture = McpServerFixture(server)

        try {
            val firstConnection = async { firstFixture.connect() }
            constructionStarted.await()
            val secondConnection = async { secondFixture.connect() }
            yield()

            assertEquals(1, constructionCount.get())
            assertFalse(secondConnection.isCompleted, "the second connection should wait for the initialization mutex")

            releaseConstruction.complete(Unit)
            assertNotNull(firstConnection.await())
            assertNotNull(secondConnection.await())
            assertEquals(1, constructionCount.get())
            assertTrue(firstFixture.client.listTools().tools.isNotEmpty())
            assertTrue(secondFixture.client.listTools().tools.isNotEmpty())
        } finally {
            firstFixture.client.close()
            secondFixture.client.close()
            server.stop()
        }
    }

    @Test
    fun connectionAfterStopFailsWithoutBuildingServer() = runTest(timeout = 2.minutes) {
        val constructionCount = AtomicInteger()
        val server = object : SourcesMcpServer(env) {
            override suspend fun buildServer(): Server {
                constructionCount.incrementAndGet()
                return super.buildServer()
            }
        }
        server.stop()
        val transports = ChannelTransport.createLinkedPair()

        val failure = assertFailsWith<IllegalStateException> {
            server.connect(transports.serverTransport)
        }

        assertEquals("Server has been stopped", failure.message)
        assertEquals(0, constructionCount.get())
    }

    @Test
    fun stopDuringConnectionWaitsForSessionCreationThenCloses() = runTest(timeout = 2.minutes) {
        val constructionStarted = CompletableDeferred<Unit>()
        val releaseConstruction = CompletableDeferred<Unit>()
        val initialCleanup = CountDownLatch(1)
        val cleanupService = RecordingCleanupService(env, initialCleanup, Duration.ofMillis(20))
        val server = object : SourcesMcpServer(env, cleanupService) {
            override suspend fun buildServer(): Server {
                constructionStarted.complete(Unit)
                releaseConstruction.await()
                return super.buildServer()
            }
        }
        val connectionTransports = ChannelTransport.createLinkedPair()
        val sessionClosed = CompletableDeferred<Unit>()

        val connection = async { server.connect(connectionTransports.serverTransport) }
        constructionStarted.await()
        val stopJob = launch { server.stop() }
        yield()

        assertFalse(stopJob.isCompleted, "stop should wait while connection construction holds the mutex")

        releaseConstruction.complete(Unit)
        val session = connection.await()
        session.onClose { sessionClosed.complete(Unit) }
        stopJob.join()

        assertTrue(stopJob.isCompleted)
        sessionClosed.await()
        initialCleanup.await(2, TimeUnit.SECONDS)
        val callsAtStop = cleanupService.cleanupCalls.get()
        val expiredView = createExpiredView(env.viewsDir, "after-interleaved-stop")
        Thread.sleep(100)
        assertEquals(callsAtStop, cleanupService.cleanupCalls.get())
        assertTrue(expiredView.exists(), "cleanup should be stopped after the interleaved shutdown")

        val afterStopTransports = ChannelTransport.createLinkedPair()
        val failure = assertFailsWith<IllegalStateException> {
            server.connect(afterStopTransports.serverTransport)
        }
        assertEquals("Server has been stopped", failure.message)
    }

    private fun io.modelcontextprotocol.kotlin.sdk.types.CallToolResult.markdown(): String =
        content.filterIsInstance<TextContent>().joinToString("\n") { it.text }

    private fun String.renderedFields(): Map<String, String> = lineSequence()
        .mapNotNull { line ->
            val separator = line.indexOf(": ")
            if (separator < 0) null else line.substring(0, separator) to line.substring(separator + 2)
        }
        .toMap()

    private fun createExpiredView(viewsDir: Path, name: String): Path {
        val viewDir = viewsDir.resolve(name)
        viewDir.createDirectories()
        val oldTimestamp = Instant.now().minusSeconds(7200)
        viewDir.resolve("manifest.json").writeText(
            """{"sessionId":"test","timestamp":"$oldTimestamp","projectRoot":"fixture","scopes":[],"depHash":"abc","dependencies":[]}"""
        )
        return viewDir
    }

    private fun buildConfigAppVersion(): String =
        Class.forName("dev.rnett.sources.mcp.BuildConfig").getField("APP_VERSION").get(null) as String

    private class RecordingCleanupService(
        env: SourcesMcpEnvironment,
        private val initialCleanup: CountDownLatch,
        cleanupInterval: Duration,
    ) : ViewCleanupService(env, maxAge = Duration.ofSeconds(1), cleanupInterval = cleanupInterval) {
        val cleanupCalls = AtomicInteger()

        override fun cleanup() {
            super.cleanup()
            cleanupCalls.incrementAndGet()
            initialCleanup.countDown()
        }
    }
}
