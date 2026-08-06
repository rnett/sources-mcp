package dev.rnett.sources.mcp

import java.util.concurrent.TimeUnit

/**
 * Probes for external toolchains used by gated analyzer integration tests.
 *
 * Each probe runs the tool via [ProcessBuilder] with a timed [Process.waitFor] and
 * [destroyForcibly] on timeout (project Invariant #18), returning `false` on any error,
 * timeout, or non-zero exit. Tests consuming these probes MUST gate on JUnit 5 assumptions so
 * that a missing toolchain is reported as skipped, never failed.
 */
fun goToolchainAvailable(): Boolean = isToolAvailable("go", listOf("version"))

fun pythonInspectorAvailable(): Boolean = isToolAvailable("python-inspector", listOf("--help"))

/**
 * Probes for the npm CLI. On Windows the launcher is `npm.cmd`, matching how ORT itself invokes npm.
 */
fun npmToolchainAvailable(): Boolean =
    isToolAvailable(if (isWindowsOs()) "npm.cmd" else "npm", listOf("--version"))

private fun isWindowsOs(): Boolean =
    System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

/**
 * Runs `tool` with [args]; returns `true` only if the process starts, exits within the bound,
 * and reports exit code 0. Returns `false` on any error, timeout, or non-zero exit.
 */
fun isToolAvailable(tool: String, args: List<String> = listOf("--version")): Boolean {
    return try {
        val process = ProcessBuilder(listOf(tool) + args)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()

        val finished = process.waitFor(30, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            process.waitFor()
            false
        } else {
            process.exitValue() == 0
        }
    } catch (e: Exception) {
        false
    }
}
