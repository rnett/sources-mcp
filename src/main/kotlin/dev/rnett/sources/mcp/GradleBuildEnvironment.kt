package dev.rnett.sources.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.VcsInfo
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Deterministic result of Gradle build-dependency discovery.
 *
 * [Success] carries the resolved buildscript classpath (direct + transitive); [Failure] degrades to
 * an empty supplementary list with a sanitized, path-free [sanitizedMessage]. Supplementary discovery
 * is best-effort and non-fatal: callers always treat [Failure] as empty and never fail `sync`.
 */
sealed interface BuildEnvironmentResult {
    data class Success(val packages: List<Package>) : BuildEnvironmentResult
    data class Failure(
        val reason: BuildEnvironmentFailureReason,
        val sanitizedMessage: String,
    ) : BuildEnvironmentResult
}

/** Observable reason for a [BuildEnvironmentResult.Failure], surfaced (path-free) to the client. */
enum class BuildEnvironmentFailureReason {
    NO_GRADLE,
    TIMEOUT,
    NETWORK,
    PARSE,
}

/**
 * Resolves the Gradle executable, preferring `projectRoot/gradlew[.bat]` when it is a regular file.
 * When no wrapper exists, `gradle` on PATH is used (resolved by the ProcessBuilder spawn at runtime).
 */
object GradleExecutableResolver {
    fun findGradleExecutable(projectRoot: Path): Path? {
        val base = projectRoot.resolve("gradlew")
        val bat = projectRoot.resolve("gradlew.bat")
        return when {
            Files.isRegularFile(base) -> base
            Files.isRegularFile(bat) -> bat
            else -> null
        }
    }
}

/** Result of a single `buildEnvironment` subprocess run, distinguishing timeout from other failures. */
sealed interface RunOutcome {
    data class Output(val text: String) : RunOutcome
    object Timeout : RunOutcome
    object Failed : RunOutcome
}

/**
 * Strategy for running the `gradle buildEnvironment` subprocess. Injected as a function-producing
 * collaborator so the resolver's orchestration (path guards, timeout/network mapping, parse) is
 * deterministic in tests without spawning real processes.
 */
interface GradleRunStrategy {
    suspend fun run(
        executable: Path?,
        projectRoot: Path,
        timeoutMs: Long,
        offline: Boolean,
        maxOutputBytes: Int,
    ): RunOutcome
}

/**
 * Real [GradleRunStrategy] backed by [ProcessBuilder]. The process factory ([spawner]) is injectable
 * for deterministic tests; it receives the resolved command, working directory, and error-redirect
 * flag. Uses timed `waitFor` + `destroyForcibly` (Invariants #18/#21) and bounds output to
 * [maxOutputBytes] bytes.
 */
internal class ProcessGradleRunStrategy(
    private val spawner: (command: List<String>, directory: java.io.File, redirectErrorStream: Boolean) -> Process =
        { command, directory, redirect ->
            ProcessBuilder(command).directory(directory).redirectErrorStream(redirect).start()
        },
) : GradleRunStrategy {
    private val logger = LoggerFactory.getLogger(ProcessGradleRunStrategy::class.java)
    override suspend fun run(
        executable: Path?,
        projectRoot: Path,
        timeoutMs: Long,
        offline: Boolean,
        maxOutputBytes: Int,
    ): RunOutcome {
        val args = buildList {
            add(executable?.toString() ?: "gradle")
            add("buildEnvironment")
            add("--console=plain")
            add("--quiet")
            if (offline) add("--offline")
        }
        return try {
            val process = spawner(args, projectRoot.toFile(), true)
            process.inputStream.use { stream ->
                val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    logger.warn("Gradle buildEnvironment timed out for {}", projectRoot.fileName)
                    return RunOutcome.Timeout
                }
                // Bound output to maxOutputBytes; truncation is acceptable defensive behavior.
                RunOutcome.Output(String(stream.readNBytes(maxOutputBytes), Charsets.UTF_8))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Gradle buildEnvironment subprocess failed for {}", projectRoot.fileName, e)
            RunOutcome.Failed
        }
    }
}

/**
 * Strategy for parsing `gradle buildEnvironment` stdout into coordinate strings
 * (`group:name:version`, honoring `-> selected` substitutions).
 */
interface BuildEnvironmentParseStrategy {
    fun parse(output: String, maxCoordinates: Int): List<String>
}

/**
 * Parses dependency-tree lines from `buildEnvironment` output. The supplied dependency graph of the
 * `buildEnvironment` task is a tree whose lines begin with `+---`, `\\---`, or a `|` nesting bar
 * (nested children appear as `|    +--- ...`); each declared coordinate is printed as
 * `group:name:version` followed by an optional `-> selected` substitution.
 * Log lines (`Downloading ...`) and config-cache warnings do not match the line prefix and are
 * ignored (the strip is retained as a defensive measure).
 */
class RegexTreeParser : BuildEnvironmentParseStrategy {
    private val treeLine = Regex(
        """^\s*(?:\+---|\\---|\|).*?\b([a-zA-Z0-9._-]+):([a-zA-Z0-9._-]+):([a-zA-Z0-9._.\-+]+)"""
    )
    private val selection = Regex("->\\s*([a-zA-Z0-9._.\\-+]+)")

    override fun parse(output: String, maxCoordinates: Int): List<String> {
        val coordinates = LinkedHashMap<String, String>() // key = group:name, value = selected version
        for (rawLine in output.lineSequence()) {
            if (coordinates.size >= maxCoordinates) break
            // Defensively strip (c)/(*) markers that signal resolution before matching.
            val line = rawLine.replace(Regex("\\([c*]\\)"), "")
            val match = treeLine.find(line) ?: continue
            val group = match.groupValues[1]
            val name = match.groupValues[2]
            var version = match.groupValues[3]
            // Honor `-> selected` substitutions: the selected coordinate is authoritative.
            selection.find(line)?.let { version = it.groupValues[1] }
            coordinates["$group:$name"] = version
        }
        return coordinates.entries.take(maxCoordinates).map { (key, version) -> "$key:$version" }
    }
}

/**
 * Runs `gradle buildEnvironment` for a single project root and parses the resolved buildscript
 * classpath (direct + transitive) into supplementary [Package]s.
 *
 * Online by default; `SOURCES_MCP_BUILD_ENV_OFFLINE=true` appends `--offline`. Per-root timeout via
 * `SOURCES_MCP_BUILD_ENV_TIMEOUT_MS` (default 90000 ms). Output is capped (2 MiB). The subprocess runs
 * on [Dispatchers.IO] with timed `waitFor` + `destroyForcibly` (Invariants #18/#21), rethrows
 * [CancellationException] (Invariant #25), and validates the root is non-UNC with length < 260
 * before `ProcessBuilder.directory()` (Invariant #17).
 */
class GradleBuildEnvironmentResolver(
    private val parseStrategy: BuildEnvironmentParseStrategy = RegexTreeParser(),
    private val timeoutMs: Long = GradleBuildEnvironmentResolver.envTimeoutMs(),
    private val offline: Boolean = GradleBuildEnvironmentResolver.envOffline(),
    private val maxCoordinates: Int = 500,
    private val maxOutputBytes: Int = GradleBuildEnvironmentResolver.MAX_OUTPUT_BYTES,
    private val runStrategy: GradleRunStrategy = ProcessGradleRunStrategy(),
) {
    private val logger = LoggerFactory.getLogger(GradleBuildEnvironmentResolver::class.java)

    suspend fun resolve(projectRoot: Path): BuildEnvironmentResult = withContext(Dispatchers.IO) {
        try {
            val rootText = projectRoot.toString()
            if (isUncPathPrefix(rootText) || rootText.length >= 260) {
                return@withContext BuildEnvironmentResult.Failure(
                    BuildEnvironmentFailureReason.PARSE,
                    "invalid project root",
                )
            }
            val executable = GradleExecutableResolver.findGradleExecutable(projectRoot)
            if (executable == null && !gradleOnPath()) {
                return@withContext BuildEnvironmentResult.Failure(
                    BuildEnvironmentFailureReason.NO_GRADLE,
                    "no Gradle executable found",
                )
            }
            when (val outcome = runStrategy.run(executable, projectRoot, timeoutMs, offline, maxOutputBytes)) {
                is RunOutcome.Timeout -> BuildEnvironmentResult.Failure(
                    BuildEnvironmentFailureReason.TIMEOUT,
                    "Gradle buildEnvironment timed out",
                )
                is RunOutcome.Failed -> BuildEnvironmentResult.Failure(
                    BuildEnvironmentFailureReason.NETWORK,
                    "Gradle buildEnvironment failed",
                )
                is RunOutcome.Output -> {
                    val coordinates = parseStrategy.parse(outcome.text, maxCoordinates)
                    val packages = coordinates.mapNotNull { toPackageFromCoordinate(it) }
                        .distinctBy { it.id }
                        .take(maxCoordinates)
                    BuildEnvironmentResult.Success(packages)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Gradle buildEnvironment discovery failed", e)
            BuildEnvironmentResult.Failure(
                BuildEnvironmentFailureReason.PARSE,
                "Gradle build dependencies unavailable",
            )
        }
    }

    private fun gradleOnPath(): Boolean {
        // `gradle` may be resolved by the ProcessBuilder's PATH lookup at runtime; a missing binary
        // surfaces as a spawn failure handled in [run].
        return true
    }

    companion object {
        private const val MAX_OUTPUT_BYTES = 2 * 1024 * 1024

        private fun envTimeoutMs(): Long =
            System.getenv("SOURCES_MCP_BUILD_ENV_TIMEOUT_MS")?.toLongOrNull() ?: 90_000L

        private fun envOffline(): Boolean =
            System.getenv("SOURCES_MCP_BUILD_ENV_OFFLINE")?.toBoolean() ?: false
    }
}

/**
 * Maps a parsed `group:name:version` coordinate to a supplementary [Package] carrying a real Maven
 * identity and no fabricated version. `binaryArtifact`/`sourceArtifact`/`vcs` are explicitly EMPTY so
 * download/CAS keys resolve via the Maven `purl` (`pkg:maven/<group>/<name>@<version>`).
 */
internal fun toPackageFromCoordinate(coordinate: String): Package? {
    val parts = coordinate.split(":")
    if (parts.size != 3) return null
    val (group, name, version) = parts
    if (group.isBlank() || name.isBlank() || version.isBlank()) return null
    if (isUncPathPrefix(group) || group.length > MAX_COORDINATE_LENGTH || name.length > MAX_COORDINATE_LENGTH) {
        return null
    }
    if (group.contains("/") || group.contains("\\") || name.contains("/") || name.contains("\\")) return null
    val id = Identifier(type = "Maven", namespace = group, name = name, version = version)
    return Package(
        id = id,
        declaredLicenses = emptySet(),
        description = "Gradle buildscript classpath (supplementary, buildEnvironment)",
        homepageUrl = "",
        binaryArtifact = RemoteArtifact.EMPTY,
        sourceArtifact = RemoteArtifact.EMPTY,
        vcs = VcsInfo.EMPTY,
    )
}

private const val MAX_COORDINATE_LENGTH = 512
