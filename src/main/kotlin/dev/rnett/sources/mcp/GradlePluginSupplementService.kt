package dev.rnett.sources.mcp

import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.VcsInfo
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

/**
 * Discovers supplementary Gradle build-dependencies for a project without invoking ORT's
 * `findManagedFiles()` again (Invariant #29).
 *
 * The primary mechanism parses `gradle buildEnvironment` stdout so supplementary build dependencies
 * carry real `group:name:version`, a full transitive closure, and correct Maven `purl` CAS keys.
 * It runs best-effort and non-fatal ([BuildEnvironmentResult.Failure] degrades to empty).
 *
 * A legacy regex parser of `plugins { ... }` blocks and `buildscript.classpath` remains available only
 * behind the opt-in `SOURCES_MCP_BUILD_ENV_FALLBACK_REGEX=true` override for air-gapped emergencies;
 * it is documented as degraded/incorrect (fabricated `1.0.0`, last-dot inference).
 */
class GradlePluginSupplementService(
    private val resolver: GradleBuildEnvironmentResolver = GradleBuildEnvironmentResolver(),
    private val fallbackRegex: Boolean =
        System.getenv("SOURCES_MCP_BUILD_ENV_FALLBACK_REGEX")?.toBoolean() ?: false,
    private val maxParsedCoordinates: Int = 500,
) {
    private val logger = LoggerFactory.getLogger(GradlePluginSupplementService::class.java)

    companion object {
        const val SYNTHETIC_SCOPE = ScopeFilterService.GRADLE_PLUGINS_SCOPE
        private const val MAX_COORDINATE_LENGTH = 512
        private const val MAX_FILE_SIZE_BYTES = 2L * 1024 * 1024
    }

    /**
     * Resolves supplementary Gradle build-dependencies. Prefer the authoritative `buildEnvironment`
     * output; when [fallbackRegex] is enabled, fall back to the legacy regex scraper on failure.
     */
    suspend fun resolve(projectRoot: Path): BuildEnvironmentResult {
        val result = resolver.resolve(projectRoot)
        if (result is BuildEnvironmentResult.Success || !fallbackRegex) return result
        // Emergency fallback: scrape plugins/buildscript from managed files. Degraded/incorrect.
        val packages = fallbackRegexScrape(projectRoot)
        if (packages.isNotEmpty()) {
            return BuildEnvironmentResult.Success(packages)
        }
        return BuildEnvironmentResult.Failure(
            BuildEnvironmentFailureReason.PARSE,
            "Gradle build dependencies unavailable",
        )
    }

    private fun fallbackRegexScrape(projectRoot: Path): List<Package> {
        val coordinates = LinkedHashMap<String, String>()
        for (file in collectGradleFiles(projectRoot)) {
            if (coordinates.size >= maxParsedCoordinates) break
            try {
                val text = readFileSafely(file) ?: continue
                parsePluginsBlock(text, coordinates)
                parseBuildscriptClasspath(text, coordinates)
            } catch (e: Exception) {
                logger.debug("Fallback parse failed for Gradle file", e)
            }
            if (coordinates.size >= maxParsedCoordinates) break
        }
        return coordinates.entries.take(maxParsedCoordinates).mapNotNull { (coord, version) ->
            try {
                validateCoordinateString(coord)
                validateCoordinateString(version)
                legacyToPackage(coord, version)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun collectGradleFiles(projectRoot: Path): List<Path> {
        val directCandidates = listOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts")
            .map { projectRoot.resolve(it) }
            .filter { it.exists() && !it.isDirectory() }
        return directCandidates.take(50)
    }

    internal fun parsePluginsBlock(text: String, out: MutableMap<String, String>) {
        val pluginsBlock = Regex("""plugins\s*\{([^}]*)\}""", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1) ?: return
        val idVersion = Regex("""id\s*\(\s*["']([^"']+)["']\s*\)\s*(?:version\s*["']([^"']+)["'])?""")
        for (m in idVersion.findAll(pluginsBlock)) {
            if (out.size >= maxParsedCoordinates) break
            val id = m.groupValues[1].trim()
            val version = m.groupValues[2].trim().ifEmpty { "1.0.0" }
            if (id.isBlank()) continue
            if (isUncPathPrefix(id) || id.length > MAX_COORDINATE_LENGTH) continue
            out[id] = version
        }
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
        val cp = Regex("""classpath\s*[\(]?\s*["']([^"']+)["']""")
        for (m in cp.findAll(text)) {
            if (out.size >= maxParsedCoordinates) break
            val coord = m.groupValues[1].trim()
            if (isUncPathPrefix(coord) || coord.length > MAX_COORDINATE_LENGTH) continue
            val parts = coord.split(":")
            if (parts.size == 3) {
                out["${parts[0]}:${parts[1]}"] = parts[2]
            } else if (parts.size == 2) {
                out[coord] = "1.0.0"
            }
        }
    }

    private fun legacyToPackage(coordKey: String, version: String): Package {
        val (group, name) = when {
            coordKey.contains(":") -> {
                val p = coordKey.split(":", limit = 3)
                p[0] to p[1]
            }
            coordKey.contains(".") -> {
                val lastDot = coordKey.lastIndexOf('.')
                coordKey.substring(0, lastDot) to coordKey.substring(lastDot + 1)
            }
            else -> "unknown" to coordKey
        }
        val id = Identifier(type = "Maven", namespace = group, name = name, version = version)
        return Package(
            id = id,
            declaredLicenses = emptySet(),
            description = "Gradle plugin (supplementary, fallback)",
            homepageUrl = "",
            binaryArtifact = RemoteArtifact.EMPTY,
            sourceArtifact = RemoteArtifact.EMPTY,
            vcs = VcsInfo.EMPTY,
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
}
