package dev.rnett.sources.mcp.logging

import ch.qos.logback.core.ContextBase
import ch.qos.logback.core.status.ErrorStatus
import ch.qos.logback.core.status.InfoStatus
import ch.qos.logback.core.status.WarnStatus
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Isolated
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.assertEquals

// Replaces System.err for the JVM, so no other test may run alongside it.
@Isolated
class StderrStatusListenerTest {
    @Test
    fun printsOnlyWarningsAndErrorsBothRetrospectiveAndLive() {
        val context = ContextBase()
        val statusManager = context.statusManager
        val listener = StderrStatusListener().apply { this.context = context }

        val stderr = captureStderr {
            statusManager.add(InfoStatus("info before start", this))
            statusManager.add(WarnStatus("warn before start", this))
            statusManager.add(ErrorStatus("error before start", this))
            statusManager.add(listener)
            listener.start()
            statusManager.add(InfoStatus("info after start", this))
            statusManager.add(WarnStatus("warn after start", this))
            statusManager.add(ErrorStatus("error after start", this))
        }

        val printed = stderr.lines().filter { it.isNotBlank() }.map { it.substringAfter(" - ") }
        assertEquals(listOf("warn before start", "error before start", "warn after start", "error after start"), printed)
    }

    private fun captureStderr(block: () -> Unit): String {
        val original = System.err
        val captured = ByteArrayOutputStream()
        System.setErr(PrintStream(captured, true, Charsets.UTF_8))
        try {
            block()
        } finally {
            System.setErr(original)
        }
        return captured.toString(Charsets.UTF_8)
    }
}
