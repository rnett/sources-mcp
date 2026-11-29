package dev.rnett.sources.mcp.logging

import ch.qos.logback.core.spi.ContextAwareBase
import ch.qos.logback.core.spi.LifeCycle
import ch.qos.logback.core.status.Status
import ch.qos.logback.core.status.StatusListener
import ch.qos.logback.core.util.StatusPrinter

/**
 * Logback status listener that prints logback's own warnings and errors, configuration problems
 * included, to stderr and drops its info messages. Registering any status listener also stops logback
 * from printing its whole status history to stdout when configuration reports a warning or error, and
 * stdout is the MCP stdio JSON-RPC channel.
 *
 * Statuses logged before [start], during logback startup, are printed by [start] under the same filter.
 * This doesn't extend `OnPrintStreamStatusListenerBase`, whose retrospective printing bypasses
 * [addStatusEvent] and so would skip the filter.
 */
class StderrStatusListener : ContextAwareBase(), StatusListener, LifeCycle {
    @Volatile
    private var started = false

    override fun start() {
        started = true
        context?.statusManager?.copyOfStatusList?.forEach(::printIfWarnOrError)
    }

    override fun stop() {
        started = false
    }

    override fun isStarted(): Boolean = started

    override fun addStatusEvent(status: Status) {
        if (started) printIfWarnOrError(status)
    }

    private fun printIfWarnOrError(status: Status) {
        if (status.level < Status.WARN) return
        val line = StringBuilder()
        StatusPrinter.buildStr(line, "", status)
        System.err.print(line)
    }
}
