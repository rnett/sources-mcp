package dev.rnett.sources.mcp

import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.ClientOptions
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi::class)
class SourcesMcpServerTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun concurrentConnectsBuildServerOnce() = runTest(timeout = 10.seconds) {
        val env = SourcesMcpEnvironment(tempDir.resolve("concurrent"))
        val cleanupService = ViewCleanupService(env)
        val constructionCount = AtomicInteger()
        val constructionStarted = CompletableDeferred<Unit>()
        val releaseConstruction = CompletableDeferred<Unit>()
        val server = object : SourcesMcpServer(env, cleanupService) {
            override suspend fun buildServer(): Server {
                constructionCount.incrementAndGet()
                constructionStarted.complete(Unit)
                releaseConstruction.await()
                return super.buildServer()
            }
        }
        val firstTransports = ChannelTransport.createLinkedPair()
        val secondTransports = ChannelTransport.createLinkedPair()
        val firstClient = testClient("first-client")
        val secondClient = testClient("second-client")

        try {
            val firstConnection = async { server.connect(firstTransports.serverTransport) }
            constructionStarted.await()
            val secondConnection = async { server.connect(secondTransports.serverTransport) }
            yield()

            assertEquals(1, constructionCount.get())
            assertFalse(secondConnection.isCompleted, "the second connect should wait for the initialization mutex")

            releaseConstruction.complete(Unit)
            assertNotNull(firstConnection.await())
            assertNotNull(secondConnection.await())
            firstClient.connect(firstTransports.clientTransport)
            secondClient.connect(secondTransports.clientTransport)

            assertEquals(1, constructionCount.get())
            assertTrue(firstClient.listTools().tools.isNotEmpty())
            assertTrue(secondClient.listTools().tools.isNotEmpty())
            assertTrue(env.viewsDir.startsWith(tempDir))
        } finally {
            firstClient.close()
            secondClient.close()
            server.stop()
        }
    }

    @Test
    fun startupFailureIsRoutedToHandler() {
        val env = SourcesMcpEnvironment(tempDir.resolve("startup-failure"))
        val cleanupService = ViewCleanupService(env)
        val startupFailure = IllegalStateException("session creation failed")
        var handledFailure: Throwable? = null
        val server = object : SourcesMcpServer(env, cleanupService) {
            override suspend fun buildServer(): Server = throw startupFailure

            override fun handleStartupFailure(cause: Throwable) {
                handledFailure = cause
            }
        }

        server.start()

        assertSame(startupFailure, handledFailure)
        assertTrue(env.workingDir.startsWith(tempDir))
        cleanupService.stop()
    }

    @Test
    fun stopDelegatesToCleanupService() = runTest(timeout = 10.seconds) {
        val env = SourcesMcpEnvironment(tempDir.resolve("stop-cleanup"))
        val initialCleanup = CountDownLatch(1)
        val cleanupService = RecordingCleanupService(env, initialCleanup, Duration.ofMillis(20))
        val server = SourcesMcpServer(env, cleanupService)
        val transports = ChannelTransport.createLinkedPair()

        server.connect(transports.serverTransport)
        assertTrue(initialCleanup.await(2, TimeUnit.SECONDS), "initial cleanup should run")
        server.stop()
        val callsAtStop = cleanupService.cleanupCalls.get()
        val expiredView = createExpiredView(env.viewsDir, "after-server-stop")

        Thread.sleep(100)

        assertTrue(expiredView.exists(), "server stop should leave views created after shutdown untouched")
        assertEquals(callsAtStop, cleanupService.cleanupCalls.get())
        assertTrue(env.viewsDir.startsWith(tempDir))
    }

    @Test
    fun shutdownHookClosesActiveSessionAndStopsCleanup() = runTest(timeout = 10.seconds) {
        val env = SourcesMcpEnvironment(tempDir.resolve("shutdown-hook"))
        val initialCleanup = CountDownLatch(1)
        val cleanupService = RecordingCleanupService(env, initialCleanup, Duration.ofMillis(20))
        val server = SourcesMcpServer(env, cleanupService)
        val transports = ChannelTransport.createLinkedPair()
        val client = testClient("shutdown-hook-client")
        val sessionClosed = CountDownLatch(1)
        val session = server.connect(transports.serverTransport)
        session.onClose { sessionClosed.countDown() }
        client.connect(transports.clientTransport)
        assertTrue(client.listTools().tools.isNotEmpty())
        assertTrue(initialCleanup.await(2, TimeUnit.SECONDS), "cleanup should be running before the hook")
        val hook = assertNotNull(server.registerShutdownHook())

        assertEquals("sources-mcp-shutdown-hook", hook.name)
        assertTrue(Runtime.getRuntime().removeShutdownHook(hook), "shutdown hook should be registered")
        hook.start()
        hook.join(2_000)

        assertFalse(hook.isAlive, "shutdown hook should complete")
        assertTrue(sessionClosed.await(2, TimeUnit.SECONDS), "the active server session should close")
        val callsAtStop = cleanupService.cleanupCalls.get()
        val expiredView = createExpiredView(env.viewsDir, "after-shutdown-hook")
        Thread.sleep(100)

        assertTrue(expiredView.exists(), "cleanup should remain stopped after the shutdown hook")
        assertEquals(callsAtStop, cleanupService.cleanupCalls.get())
        assertTrue(env.viewsDir.startsWith(tempDir))
        client.close()
    }

    private fun testClient(name: String): Client = Client(
        clientInfo = Implementation(name = name, version = "1.0.0"),
        options = ClientOptions(),
    )

    private fun createExpiredView(viewsDir: Path, name: String): Path {
        val viewDir = viewsDir.resolve(name)
        viewDir.createDirectories()
        val oldTimestamp = Instant.now().minusSeconds(7200)
        viewDir.resolve("manifest.json").writeText(
            """{"sessionId":"test","timestamp":"$oldTimestamp","projectRoot":"fixture","scopes":[],"depHash":"abc","dependencies":[]}"""
        )
        return viewDir
    }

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
