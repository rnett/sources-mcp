package dev.rnett.sources.mcp

import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.ClientOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi::class)
class SourcesMcpServerReadinessIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun blockedInitialCleanupDoesNotBlockServerReadiness() = runTest(timeout = 10.seconds) {
        val cleanupLatch = CountDownLatch(1)
        val cleanupStarted = CountDownLatch(1)
        val cleaned = AtomicBoolean()
        val env = SourcesMcpEnvironment(tempDir)
        val cleanupService = BlockingCleanupService(env, cleanupLatch, cleanupStarted, cleaned)
        val server = SourcesMcpServer(env, cleanupService)
        val transports = ChannelTransport.createLinkedPair()
        val client = Client(
            clientInfo = Implementation(name = "readiness-test", version = "1.0.0"),
            options = ClientOptions(),
        )

        try {
            server.connect(transports.serverTransport)
            assertTrue(cleanupStarted.await(2, TimeUnit.SECONDS), "initial cleanup should start in the background")
            client.connect(transports.clientTransport)

            val tools = client.listTools()
            assertTrue(tools.tools.any { it.name == "sync_dependencies" })
            assertTrue(tools.tools.any { it.name == "check_dependencies" })
        } finally {
            cleanupLatch.countDown()
            assertTrue(waitUntil { cleaned.get() }, "blocked cleanup should complete after release")
            client.close()
            server.stop()
        }
    }

    private fun waitUntil(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }

    private class BlockingCleanupService(
        env: SourcesMcpEnvironment,
        private val cleanupLatch: CountDownLatch,
        private val cleanupStarted: CountDownLatch,
        private val cleaned: AtomicBoolean,
    ) : ViewCleanupService(env) {
        override fun cleanup() {
            cleanupStarted.countDown()
            cleanupLatch.await()
            cleaned.set(true)
            super.cleanup()
        }
    }
}
