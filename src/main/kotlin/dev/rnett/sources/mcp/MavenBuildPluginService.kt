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
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

/**
 * Discovers Maven build extensions and plugins (.mvn/extensions.xml + pom build plugins).
 * Reuses single managed-file scan; never calls findManagedFiles() (Invariant #29).
 */
class MavenBuildPluginService(
    private val maxParsedCoordinates: Int = 500,
    private val subprocessTimeoutSeconds: Long = 30L
) {
    private val logger = LoggerFactory.getLogger(MavenBuildPluginService::class.java)

    companion object {
        const val SYNTHETIC_SCOPE = ScopeFilterService.MAVEN_EXTENSIONS_SCOPE
        private const val MAX_COORDINATE_LENGTH = 512
        private const val MAX_FILE_SIZE_BYTES = 2L * 1024 * 1024
    }

    suspend fun discover(projectRoot: Path, managedFiles: Analyzer.ManagedFileInfo): List<Package> = withContext(Dispatchers.IO) {
        try {
            discoverInternal(projectRoot, managedFiles)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Maven build plugin discovery failed", e)
            throw IllegalStateException("Maven build plugin discovery failed")
        }
    }

    private suspend fun discoverInternal(projectRoot: Path, managedFiles: Analyzer.ManagedFileInfo): List<Package> {
        val pomFiles = collectPomFiles(projectRoot, managedFiles)
        val coordinates = LinkedHashMap<String, String>()

        val extensionsFile = projectRoot.resolve(".mvn/extensions.xml")
        if (extensionsFile.exists() && !extensionsFile.isDirectory()) {
            try {
                parseExtensionsXml(extensionsFile, coordinates)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug("Failed to parse extensions.xml", e)
            }
        }

        for (pom in pomFiles) {
            if (coordinates.size >= maxParsedCoordinates) break
            try {
                parsePomBuildPlugins(pom, coordinates)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug("Failed to parse pom", e)
            }
        }

        return coordinates.entries.take(maxParsedCoordinates).mapNotNull { (coord, version) ->
            try {
                require(coord.length <= MAX_COORDINATE_LENGTH)
                require(!isUncPathPrefix(coord))
                require(version.length <= MAX_COORDINATE_LENGTH)
                require(!isUncPathPrefix(version))
                toPackage(coord, version)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun collectPomFiles(projectRoot: Path, managedFiles: Analyzer.ManagedFileInfo): List<Path> {
        val fromManaged = managedFiles.managedFiles.values.flatten().map { it.toPath() }
            .filter { it.fileName.toString() == "pom.xml" }
        val direct = projectRoot.resolve("pom.xml").takeIf { it.exists() && !it.isDirectory() }?.let { listOf(it) } ?: emptyList()
        return (fromManaged + direct).distinct().take(50)
    }

    internal fun parseExtensionsXml(file: Path, out: MutableMap<String, String>) {
        if (Files.size(file) > MAX_FILE_SIZE_BYTES) return
        val text = file.readText()
        if (text.length > MAX_FILE_SIZE_BYTES) return
        val dbf = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
        val doc = dbf.newDocumentBuilder().parse(file.toFile())
        val extensions = doc.getElementsByTagName("extension")
        for (i in 0 until extensions.length) {
            if (out.size >= maxParsedCoordinates) break
            val node = extensions.item(i)
            val children = node.childNodes
            var groupId: String? = null
            var artifactId: String? = null
            var version: String? = null
            for (j in 0 until children.length) {
                val c = children.item(j)
                when (c.nodeName) {
                    "groupId" -> groupId = c.textContent?.trim()
                    "artifactId" -> artifactId = c.textContent?.trim()
                    "version" -> version = c.textContent?.trim()
                }
            }
            if (groupId.isNullOrBlank() || artifactId.isNullOrBlank()) continue
            if (isUncPathPrefix(groupId) || isUncPathPrefix(artifactId)) continue
            val key = "$groupId:$artifactId"
            if (key.length > MAX_COORDINATE_LENGTH) continue
            out[key] = version?.takeIf { it.isNotBlank() } ?: "1.0.0"
        }
    }

    internal fun parsePomBuildPlugins(file: Path, out: MutableMap<String, String>) {
        if (Files.size(file) > MAX_FILE_SIZE_BYTES) return
        val text = file.readText()
        if (text.length > MAX_FILE_SIZE_BYTES) return
        val dbf = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
        val doc = dbf.newDocumentBuilder().parse(file.toFile())
        val plugins = doc.getElementsByTagName("plugin")
        for (i in 0 until plugins.length) {
            if (out.size >= maxParsedCoordinates) break
            val node = plugins.item(i)
            val children = node.childNodes
            var groupId: String? = null
            var artifactId: String? = null
            var version: String? = null
            for (j in 0 until children.length) {
                val c = children.item(j)
                when (c.nodeName) {
                    "groupId" -> groupId = c.textContent?.trim()
                    "artifactId" -> artifactId = c.textContent?.trim()
                    "version" -> version = c.textContent?.trim()
                }
            }
            if (artifactId.isNullOrBlank()) continue
            val g = groupId?.takeIf { it.isNotBlank() } ?: "org.apache.maven.plugins"
            if (isUncPathPrefix(g) || isUncPathPrefix(artifactId)) continue
            val key = "$g:$artifactId"
            if (key.length > MAX_COORDINATE_LENGTH) continue
            out[key] = version?.takeIf { it.isNotBlank() } ?: "1.0.0"
        }
    }

    private fun toPackage(coordKey: String, version: String): Package {
        val parts = coordKey.split(":", limit = 2)
        val group = parts.getOrElse(0) { "unknown" }
        val name = parts.getOrElse(1) { coordKey }
        val id = Identifier(type = "Maven", namespace = group, name = name, version = version)
        return Package(
            id = id,
            declaredLicenses = emptySet(),
            description = "Maven build plugin (supplementary)",
            homepageUrl = "",
            binaryArtifact = RemoteArtifact.EMPTY,
            sourceArtifact = mavenCentralSourcesArtifact(group, name, version),
            vcs = VcsInfo.EMPTY
        )
    }

    suspend fun runMavenVersionCheck(projectRoot: Path): String? = withContext(Dispatchers.IO) {
        try {
            val pb = ProcessBuilder("mvn", "--version").directory(projectRoot.toFile()).redirectErrorStream(true)
            val process = pb.start()
            val finished = process.waitFor(subprocessTimeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                logger.warn("Maven version check timed out")
                return@withContext null
            }
            process.inputStream.bufferedReader().readText().take(2048)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Maven version check failed", e)
            null
        }
    }
}
