package dev.rnett.sources.mcp.logging

import ch.qos.logback.core.status.OnPrintStreamStatusListenerBase
import java.io.FileOutputStream
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Logback status listener that appends logback's own status messages, configuration problems
 * included, to [file]. Registering any status listener also stops logback from printing its whole
 * status history to stdout when configuration reports a warning or error, and stdout is the MCP
 * stdio JSON-RPC channel. When [file] can't be opened, status messages go to stderr, never stdout.
 */
class FileStatusListener : OnPrintStreamStatusListenerBase() {
    /** Path of the file status messages are appended to; set by the nested `<file>` element in `logback.xml`. */
    var file: String? = null

    private var stream: PrintStream? = null

    init {
        // Statuses logged before this listener registered (logback startup) are written too.
        setRetrospective(Long.MAX_VALUE)
    }

    override fun getPrintStream(): PrintStream = stream ?: System.err

    override fun start() {
        stream = file?.let(::openForAppend)
        super.start()
    }

    override fun stop() {
        super.stop()
        stream?.close()
        stream = null
    }

    private fun openForAppend(path: String): PrintStream? = try {
        val target = Path.of(path)
        target.parent?.let { Files.createDirectories(it) }
        PrintStream(FileOutputStream(target.toFile(), true), true, Charsets.UTF_8)
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
