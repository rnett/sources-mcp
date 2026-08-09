package dev.rnett.sources.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.VcsInfo
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

/**
 * Discovers direct Gradle build-time artifacts (plugins block + buildscript.classpath)
 * without invoking ORT's findManagedFiles() again (Invariant #29).
 *
 * All file I/O runs in [Dispatchers.IO] (Invariant #21), parsed coordinate maps are bounded
 * (Invariant #30), strings are validated before Path construction (Invariant #17),
 * error messages are path-free (Invariant #24), and cancellation propagates (Invariant #25).
 * Any subprocess invocation uses timed waitFor + destroyForcibly (Invariants #18/#21).
 */
class GradlePluginSupplementService(
    private val maxParsedCoordinates: Int = 500,
    private val subprocessTimeoutSeconds: Long = 30L
) {
    private val logger = LoggerFactory.getLogger(GradlePluginSupplementService::class.java)

    companion object {
        const val SYNTHETIC_SCOPE = ScopeFilterService.GRADLE_PLUGINS_SCOPE
        private const val MAX_COORDINATE_LENGTH = 512
        private const val MAX_FILE_SIZE_BYTES = 2L * 1024 * 1024
    }

    /**
     * Reuses the single managed-file scan produced by [DependencyAnalyzer.analyzeDependencies].
     * Never calls findManagedFiles() itself.
     */
    suspend fun discover(
        projectRoot: Path,
        managedFiles: Analyzer.ManagedFileInfo
    ): List<Package> = withContext(Dispatchers.IO) {
        try {
            discoverInternal(projectRoot, managedFiles)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Path-free error surface (Invariant #24): log full context, throw sanitized.
            logger.warn("Gradle plugin supplement discovery failed", e)
            throw IllegalStateException("Gradle plugin supplement discovery failed")
        }
    }

    private suspend fun discoverInternal(
        projectRoot: Path,
        managedFiles: Analyzer.ManagedFileInfo
    ): List<Package> {
        // Derive candidate Gradle files from the existing scan + direct project scan without ORT call.
        val gradleFiles = collectGradleFiles(projectRoot, managedFiles)
        val coordinates = LinkedHashMap<String, String>()

        for (file in gradleFiles) {
            if (coordinates.size >= maxParsedCoordinates) break
            try {
                val text = readFileSafely(file) ?: continue
                parsePluginsBlock(text, coordinates)
                parseBuildscriptClasspath(text, coordinates)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug("Failed to parse Gradle file", e)
            }
            if (coordinates.size >= maxParsedCoordinates) break
        }

        return coordinates.entries.take(maxParsedCoordinates).mapNotNull { (coord, version) ->
            try {
                validateCoordinateString(coord)
                validateCoordinateString(version)
                toPackage(coord, version)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun collectGradleFiles(projectRoot: Path, managedFiles: Analyzer.ManagedFileInfo): List<Path> {
        val fromManaged = managedFiles.managedFiles.values.flatten()
            .map { it.toPath() }
            .filter { it.fileName.toString().let { n -> n == "build.gradle" || n == "build.gradle.kts" || n == "settings.gradle" || n == "settings.gradle.kts" } }

        // Also look for files directly under projectRoot without ORT scan (still bounded).
        val directCandidates = listOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts")
            .map { projectRoot.resolve(it) }
            .filter { it.exists() && !it.isDirectory() }

        return (fromManaged + directCandidates).distinct().take(50)
    }

    internal fun parsePluginsBlock(text: String, out: MutableMap<String, String>) {
        // Matches: id("group:name") version "1.0"  or  id 'group:name' version '1.0'  or kotlin("jvm") version "1.9.0"
        val pluginsBlock = Regex("""plugins\s*\{([^}]*)\}""", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1) ?: return
        // id("...") version "..."
        val idVersion = Regex("""id\s*\(\s*["']([^"']+)["']\s*\)\s*(?:version\s*["']([^"']+)["'])?""")
        for (m in idVersion.findAll(pluginsBlock)) {
            if (out.size >= maxParsedCoordinates) break
            val id = m.groupValues[1].trim()
            val version = m.groupValues[2].trim().ifEmpty { "1.0.0" }
            if (id.isBlank()) continue
            if (isUncPathPrefix(id) || id.length > MAX_COORDINATE_LENGTH) continue
            out[id] = version
        }
        // kotlin("jvm") version "..."
        val kotlinPlugin = Regex("""kotlin\s*\(\s*["']([^"']+)["']\s*\)\s*(?:version\s*["']([^"']+)["'])?""")
        for (m in kotlinPlugin.findAll(pluginsBlock)) {
            if (out.size >= maxParsedCoordinates) break
            val artifact = m.groupValues[1].trim()
            val version = m.groupValues[2].trim().ifEmpty { "1.0.0" }
            val coord = "org.jetbrains.kotlin:kotlin-gradle-plugin:$artifact"
            if (isUncPathPrefix(coord) || coord.length > MAX_COORDINATE_LENGTH) continue
            out[coord] = version
        }
    }

    internal fun parseBuildscriptClasspath(text: String, out: MutableMap<String, String>) {
        // Matches classpath("group:name:version") or classpath 'group:name:version'
        val cp = Regex("""classpath\s*[\(]?\s*["']([^"']+)["']""")
        for (m in cp.findAll(text)) {
            if (out.size >= maxParsedCoordinates) break
            val coord = m.groupValues[1].trim()
            if (isUncPathPrefix(coord) || coord.length > MAX_COORDINATE_LENGTH) continue
            // coord is group:name:version
            val parts = coord.split(":")
            if (parts.size == 3) {
                val key = "${parts[0]}:${parts[1]}"
                out[key] = parts[2]
            } else if (parts.size == 2) {
                out[coord] = "1.0.0"
            }
        }
    }

    private fun toPackage(coordKey: String, version: String): Package {
        // coordKey can be plugin id or group:name
        val (group, name) = when {
            coordKey.contains(":") -> {
                val p = coordKey.split(":", limit = 3)
                p[0] to p[1]
            }
            coordKey.contains(".") -> {
                // plugin id like org.jetbrains.kotlin.jvm -> map to group:name
                val lastDot = coordKey.lastIndexOf('.')
                coordKey.substring(0, lastDot) to coordKey.substring(lastDot + 1)
            }
            else -> "unknown" to coordKey
        }
        val id = Identifier(type = "Gradle", namespace = group, name = name, version = version)
        return Package(
            id = id,
            declaredLicenses = emptySet(),
            description = "Gradle plugin (supplementary)",
            homepageUrl = "",
            binaryArtifact = RemoteArtifact.EMPTY,
            sourceArtifact = RemoteArtifact.EMPTY,
            vcs = VcsInfo.EMPTY
        )
    }

    private fun readFileSafely(file: Path): String? {
        if (!file.exists() || file.isDirectory()) return null
        if (Files.size(file) > MAX_FILE_SIZE_BYTES) return null
        val text = file.readText()
        if (text.length > MAX_FILE_SIZE_BYTES) return null
        return text
    }

    private fun validateCoordinateString(raw: String) {
        require(raw.length <= MAX_COORDINATE_LENGTH) { "Coordinate too long" }
        require(!isUncPathPrefix(raw)) { "UNC coordinate rejected" }
        require(!raw.contains("/") && !raw.contains("\\")) { "Coordinate contains path separator" }
    }

    /** Example subprocess with timed waitFor + destroyForcibly (Invariants #18/#21). */
    suspend fun runGradleVersionCheck(projectRoot: Path): String? = withContext(Dispatchers.IO) {
        try {
            val pb = ProcessBuilder("gradle", "--version")
                .directory(projectRoot.toFile())
                .redirectErrorStream(true)
            val process = pb.start()
            val finished = process.waitFor(subprocessTimeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                logger.warn("Gradle version check timed out")
                return@withContext null
            }
            process.inputStream.bufferedReader().readText().take(2048)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Gradle version check failed", e)
            null
        }
    }
}
