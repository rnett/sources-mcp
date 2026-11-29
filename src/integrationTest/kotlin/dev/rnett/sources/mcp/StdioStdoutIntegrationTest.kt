package dev.rnett.sources.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Starts the real server over stdio in its own JVM and checks that stdout, the JSON-RPC channel,
 * carries nothing but JSON-RPC messages: logback's status messages must never reach it, including
 * when logging configuration fails.
 */
class StdioStdoutIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun stdoutCarriesOnlyJsonRpcAndANormalStartPrintsNoLogbackStatus() {
        val logDir = tempDir.resolve("logs")

        val run = runServerOverStdio(logDir)

        assertOnlyJsonRpc(run)
        val statusLines = run.stderr.lines().filter { LOGBACK_STATUS_LINE.containsMatchIn(it) }
        assertTrue(statusLines.isEmpty(), "a normal start should print no logback status lines on stderr; found:\n" + statusLines.joinToString("\n"))
        val logFiles = logDir.listDirectoryEntries().map { it.name }
        assertTrue(logFiles.none { it.startsWith("logback-status") }, "no logback status file should be created; log dir holds $logFiles")
    }

    @Test
    fun stdoutStaysJsonRpcOnlyWhenLoggingConfigurationFails() {
        // A regular file where the log directory's parent should be makes the file appender fail to start,
        // which is the kind of error logback would otherwise print to stdout with its whole status history.
        val blocker = tempDir.resolve("blocker").also { it.writeText("") }

        val run = runServerOverStdio(blocker.resolve("logs"))

        assertOnlyJsonRpc(run)
        assertContains(run.stderr, "|-ERROR", message = "the logging configuration error should be reported on stderr")
    }

    private class StdioRun(val stdoutLines: List<String>, val stderr: String)

    private fun runServerOverStdio(logDir: Path): StdioRun {
        val id = UUID.randomUUID().toString()
        val stderrFile = tempDir.resolve("stderr-$id.txt")
        // The test classpath is longer than a Windows command line allows, so it goes in a java @argfile.
        val argFile = tempDir.resolve("java-args-$id.txt")
        argFile.writeText("-cp \"" + System.getProperty("java.class.path").replace('\\', '/') + "\"\n")
        val java = Path.of(System.getProperty("java.home"), "bin", if (isWindows()) "java.exe" else "java")
        val builder = ProcessBuilder(java.toString(), "@$argFile", "dev.rnett.sources.mcp.SourcesMcpServerKt")
            .redirectError(stderrFile.toFile())
        builder.environment()["SOURCES_MCP_WORKING_DIR"] = tempDir.resolve("work-$id").toString()
        builder.environment()["SOURCES_MCP_LOG_DIR"] = logDir.toString()
        val process = builder.start()

        val lines = LinkedBlockingQueue<String>()
        val reader = Thread { process.inputStream.bufferedReader().useLines { it.forEach(lines::add) } }
            .apply { isDaemon = true; start() }
        try {
            process.outputStream.write((INITIALIZE_REQUEST + "\n").toByteArray(Charsets.UTF_8))
            process.outputStream.flush()
            val response = lines.poll(60, TimeUnit.SECONDS)
                ?: fail("no stdout line within 60s; stderr: " + stderrFile.readText())
            process.outputStream.close()
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(15, TimeUnit.SECONDS)
            }
            reader.join(TimeUnit.SECONDS.toMillis(5))
            return StdioRun(listOf(response) + lines.toList(), stderrFile.readText())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun assertOnlyJsonRpc(run: StdioRun) {
        val notJsonRpc = run.stdoutLines.filterNot { it.isJsonRpcMessage() }
        assertTrue(notJsonRpc.isEmpty(), "stdout must carry only JSON-RPC; found:\n" + notJsonRpc.take(20).joinToString("\n"))
        val first = Json.parseToJsonElement(run.stdoutLines.first()) as JsonObject
        assertEquals(1, first["id"]?.jsonPrimitive?.int, "the first stdout line should answer the initialize request")
        assertNotNull(first["result"], "initialize should succeed: $first")
    }

    private fun String.isJsonRpcMessage(): Boolean = try {
        (Json.parseToJsonElement(this) as? JsonObject)?.get("jsonrpc")?.jsonPrimitive?.content == "2.0"
    } catch (_: Exception) {
        false
    }

    private fun isWindows() = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

    private companion object {
        val LOGBACK_STATUS_LINE = Regex("""\|-(INFO|WARN|ERROR)""")

        const val INITIALIZE_REQUEST =
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"stdout-check","version":"1"}}}"""
    }
}
