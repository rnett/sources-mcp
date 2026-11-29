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

/**
 * Probes for the Cargo (Rust) toolchain, which ORT's Cargo manager invokes via `cargo metadata`.
 */
fun cargoToolchainAvailable(): Boolean = isToolAvailable("cargo", listOf("--version"))

/**
 * Probes for Bazel, which ORT's Bazel manager requires (>= 7.0). Note Bazel also needs
 * [buildozerAvailable] for some operations.
 */
fun bazelAvailable(): Boolean = isToolAvailable("bazel", listOf("--version"))

/**
 * Probes for buildozer, an optional Bazel helper ORT shells out to when rewriting BUILD files.
 */
fun buildozerAvailable(): Boolean = isToolAvailable("buildozer", listOf("-version"))

/**
 * Probes for Composer, which ORT's Composer manager requires (>= 1.5) via `composer checkVersion()`.
 */
fun composerAvailable(): Boolean = isToolAvailable("composer", listOf("--version"))

/**
 * Probes for nuget-inspector, ORT's managed inspector for the NuGet ecosystem.
 */
fun nugetInspectorAvailable(): Boolean = isToolAvailable("nuget-inspector", listOf("--help"))

/**
 * Probes for mix_sbom, ORT's managed inspector for the Mix (Elixir) ecosystem.
 */
fun mixSbomAvailable(): Boolean = isToolAvailable("mix_sbom", listOf("--help"))

/**
 * Probes for bombom, ORT's managed inspector for the Rebar3 (Erlang) ecosystem.
 */
fun bombomAvailable(): Boolean = isToolAvailable("bombom", listOf("--help"))

/**
 * Probes for the Dart SDK CLI (which provides `dart pub`), used by ORT's Pub manager.
 * On Windows the launcher is `dart.bat`.
 */
fun dartAvailable(): Boolean =
    isToolAvailable(if (isWindowsOs()) "dart.bat" else "dart", listOf("--version"))

/**
 * Probes for Bundler (Ruby). ORT's Bundler manager requires a Gemfile/Gemfile.lock and a JRuby runtime;
 * the probe gates on the host `bundle` binary via `bundle --version` (or `bundle.bat` on Windows).
 */
fun bundlerAvailable(): Boolean =
    isToolAvailable(if (isWindowsOs()) "bundle.bat" else "bundle", listOf("--version"))

/**
 * Alias for [bundlerAvailable] — some scripts refer to the binary as `bundler`.
 */
fun bundleAvailable(): Boolean = bundlerAvailable()

/**
 * Probes for SBT (Scala). ORT's SBT manager shells out to `sbt` to generate POMs.
 */
fun sbtAvailable(): Boolean =
    isToolAvailable(if (isWindowsOs()) "sbt.bat" else "sbt", listOf("--version"))

/**
 * Probes for Stack (Haskell). ORT's Stack manager shells out to `stack`.
 */
fun stackAvailable(): Boolean = isToolAvailable("stack", listOf("--version"))

/**
 * Probes for the Bower CLI, which ORT's Bower manager (>= 1.8.8) runs for `install` and `list --json`.
 * On Windows the launcher is `bower.cmd`, matching how ORT itself invokes it.
 */
fun bowerAvailable(): Boolean =
    isToolAvailable(if (isWindowsOs()) "bower.cmd" else "bower", listOf("--version"))

/**
 * Probes for the Conan CLI (>= 1.44, < 3), which ORT's Conan manager runs for `graph info` and `inspect`.
 */
fun conanAvailable(): Boolean = isToolAvailable("conan", listOf("--version"))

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

fun gitAvailable(): Boolean = isToolAvailable("git", listOf("--version"))

fun goAvailable(): Boolean = goToolchainAvailable()
