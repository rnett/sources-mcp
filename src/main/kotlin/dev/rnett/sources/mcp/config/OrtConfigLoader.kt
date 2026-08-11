package dev.rnett.sources.mcp.config

import org.ossreviewtoolkit.model.readValue
import kotlinx.coroutines.CancellationException
import org.ossreviewtoolkit.model.config.AnalyzerConfiguration
import org.ossreviewtoolkit.model.config.OrtConfiguration
import org.ossreviewtoolkit.model.config.RepositoryAnalyzerConfiguration
import org.ossreviewtoolkit.model.config.RepositoryConfiguration
import org.ossreviewtoolkit.utils.ort.ortDataDirectory
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.exists
import com.github.benmanes.caffeine.cache.Caffeine
import java.util.concurrent.TimeUnit

const val MAX_ORT_FILE_BYTES: Long = 1L * 1024 * 1024
val GLOBAL_PROBE_ORDER = listOf("config.yml", "config.yaml")
val REPO_PROBE_ORDER = listOf(".ort.yml", ".ort.yaml", ".ort/config.yml", ".ort/config.yaml")

private val logger = LoggerFactory.getLogger(OrtConfigLoader::class.java)

fun isUncPrefix(raw: String): Boolean = raw.startsWith("\\\\") || raw.startsWith("//")

fun validateConfigFile(file: File, base: File, explicit: Boolean): Boolean {
    val path = file.path
    if (isUncPrefix(path)) return false
    if (path.length > 4096) return false
    if (path.contains("\u0000")) return false
    if (explicit && !file.isAbsolute) return false
    val sep = File.separator
    if (path.split(sep).any { it == ".." }) return false
    if (path.split("/").any { it == ".." }) return false
    if (!file.isFile) return false
    if (file.isDirectory) return false
    if (file.length() > MAX_ORT_FILE_BYTES) return false
    return true
}

fun validateDeserializedPath(raw: String): Boolean {
    if (raw.length > 4096) return false
    if (raw.contains("\u0000")) return false
    if (isUncPrefix(raw)) return false
    val sep = File.separator
    if (raw.split(sep).any { it == ".." }) return false
    if (raw.split("/").any { it == ".." }) return false
    return try {
        val p = Path.of(raw)
        p.isAbsolute && !isUncPrefix(raw)
    } catch (_: Exception) {
        false
    }
}

private fun sha256Hex(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    return digest.digest(input.toByteArray()).joinToString("") { "%02x".format(it) }
}

internal fun computeEnvSnapshotHash(env: Map<String, String> = System.getenv()): String {
    val filtered = env.filterKeys { it.startsWith("ort.") }.toSortedMap()
    val canonical = filtered.entries.joinToString("\n") { "${it.key}=${it.value}" }
    return sha256Hex(canonical).take(8)
}

internal fun computeOptionsHash(explicitGlobal: File?, explicitRepo: File?, scopes: Set<String>): String {
    val normalizedScopes = OrtConfigCacheKey.normalizeScopes(scopes).joinToString(",")
    val canonical = buildString {
        append("global=")
        append(explicitGlobal?.absolutePath ?: "")
        append(";repo=")
        append(explicitRepo?.absolutePath ?: "")
        append(";scopes=")
        append(normalizedScopes)
    }
    return sha256Hex(canonical).take(8)
}

class OrtConfigLoader(
    private val envProvider: () -> Map<String, String> = { System.getenv() },
    private val ortDataDirProvider: (File?) -> File = { explicitDir ->
        explicitDir ?: System.getenv("ORT_CONFIG_DIR")?.let(::File) ?: ortDataDirectory
    }
) {
    private val cache = Caffeine.newBuilder()
        .maximumSize(64)
        .expireAfterWrite(5, TimeUnit.MINUTES)
        .build<OrtConfigCacheKey, EffectiveOrtConfig>()

    fun resolveOrtDataDir(explicitDir: File? = null): File = ortDataDirProvider(explicitDir)

    fun discoverGlobal(projectRoot: Path, explicitGlobal: File?, dataDir: File, warnings: MutableList<ConfigWarning>): File? {
        if (explicitGlobal != null) {
            if (!validateConfigFile(explicitGlobal, dataDir, explicit = true)) {
                logger.warn("Explicit global config file failed validation: {}", explicitGlobal.path)
                return null
            }
            if (!explicitGlobal.exists() || !explicitGlobal.isFile) return null
            return explicitGlobal
        }
        val candidates = GLOBAL_PROBE_ORDER.map { name -> dataDir.resolve(name) }.filter { it.exists() && it.isFile }
        if (candidates.size > 1) {
            warnings.add(ConfigWarning(ConfigWarningCode.GLOBAL_YML_COLLISION, "Multiple global configs found; using ${candidates.first().name} (ranked first)"))
            logger.warn("GLOBAL_YML_COLLISION: multiple global configs under {}, using {}", dataDir, candidates.first())
        }
        val winner = candidates.firstOrNull()
        if (winner != null && !validateConfigFile(winner, dataDir, explicit = false)) {
            logger.warn("Discovered global config failed validation: {}", winner.path)
            return null
        }
        return winner
    }

    fun discoverRepo(projectRoot: Path, explicitRepo: File?, warnings: MutableList<ConfigWarning>): File? {
        if (explicitRepo != null) {
            if (!validateConfigFile(explicitRepo, projectRoot.toFile(), explicit = true)) {
                logger.warn("Explicit repo config file failed validation: {}", explicitRepo.path)
                return null
            }
            if (!explicitRepo.exists() || !explicitRepo.isFile) return null
            return explicitRepo
        }
        val candidates = REPO_PROBE_ORDER.map { rel -> projectRoot.resolve(rel).toFile() }.filter { it.exists() && it.isFile }
        if (candidates.size > 1) {
            warnings.add(ConfigWarning(ConfigWarningCode.REPO_ALT_COLLISION, "Multiple repo configs found; using ${candidates.first().name} (ranked first)"))
            logger.warn("REPO_ALT_COLLISION: multiple repo configs under {}, using {}", projectRoot, candidates.first())
        }
        val winner = candidates.firstOrNull()
        if (winner != null && !validateConfigFile(winner, projectRoot.toFile(), explicit = false)) {
            logger.warn("Discovered repo config failed validation: {}", winner.path)
            return null
        }
        return winner
    }

    fun loadEffective(
        projectRoot: Path,
        explicitGlobal: File? = null,
        explicitRepo: File? = null,
        scopes: Set<String> = emptySet(),
        sessionId: String? = null,
        fresh: Boolean = false,
        explicitOrtDataDir: File? = null
    ): EffectiveOrtConfig {
        val warnings = mutableListOf<ConfigWarning>()
        val dataDir = resolveOrtDataDir(explicitOrtDataDir)
        val envSnapshotHash = computeEnvSnapshotHash(envProvider())
        val optionsHash = computeOptionsHash(explicitGlobal, explicitRepo, scopes)
        val normalizedScopes = OrtConfigCacheKey.normalizeScopes(scopes)

        val globalFile = try {
            discoverGlobal(projectRoot, explicitGlobal, dataDir, warnings)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            logger.warn("Global discovery failed", e)
            null
        }
        val repoFile = try {
            discoverRepo(projectRoot, explicitRepo, warnings)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            logger.warn("Repo discovery failed", e)
            null
        }

        val globalMtime = globalFile?.let {
            try { Files.getLastModifiedTime(it.toPath()).toMillis() } catch (_: Exception) { null }
        }
        val repoMtime = repoFile?.let {
            try { Files.getLastModifiedTime(it.toPath()).toMillis() } catch (_: Exception) { null }
        }

        val cacheKey = OrtConfigCacheKey(
            projectRoot = projectRoot.toAbsolutePath().normalize(),
            ortConfigDir = dataDir,
            scopes = normalizedScopes,
            sessionId = sessionId,
            globalMtime = globalMtime,
            repoMtime = repoMtime,
            envSnapshotHash = envSnapshotHash,
            optionsHash = optionsHash
        )

        if (fresh) {
            cache.invalidate(cacheKey)
        } else {
            cache.getIfPresent(cacheKey)?.let { cached ->
                val mergedWarnings = dedupWarnings(cached.warnings + warnings)
                return cached.copy(warnings = mergedWarnings)
            }
        }

        val ortEnv = envProvider().filterKeys { it.startsWith("ort.") }
        val ortConfig: OrtConfiguration = try {
            OrtConfiguration.load(args = ortEnv.ifEmpty { null }, file = globalFile?.takeIf { it.isFile && it.length() <= MAX_ORT_FILE_BYTES })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to load global OrtConfiguration, falling back to defaults", e)
            OrtConfiguration()
        }

        val repoConfig: RepositoryConfiguration = if (repoFile != null) {
            try {
                if (!repoFile.isFile || repoFile.length() > MAX_ORT_FILE_BYTES) {
                    logger.warn("Repo config failed validation length check: {}", repoFile.path)
                    RepositoryConfiguration()
                } else {
                    repoFile.readValue<RepositoryConfiguration>()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Failed to load RepositoryConfiguration, falling back to empty", e)
                RepositoryConfiguration()
            }
        } else {
            RepositoryConfiguration()
        }

        val merged: AnalyzerConfiguration = ortConfig.analyzer.merge(repoConfig.analyzer ?: RepositoryAnalyzerConfiguration())

        val pipOptions = merged.getPackageManagerConfiguration("PIP")?.options
        val insecure = pipOptions?.get("analyzeSetupPyInsecurely")?.let { it.equals("true", ignoreCase = true) } ?: false
        if (insecure) {
            warnings.add(ConfigWarning(ConfigWarningCode.PIP_INSECURE_ENABLED, "PIP analyzeSetupPyInsecurely is enabled in effective config"))
            logger.warn("PIP_INSECURE_ENABLED")
        }

        val deduped = dedupWarnings(warnings)
        val effective = EffectiveOrtConfig(
            mergedAnalyzerConfiguration = merged,
            repositoryConfiguration = repoConfig,
            globalFile = globalFile,
            globalMtimeMs = globalMtime,
            repoFile = repoFile,
            repoMtimeMs = repoMtime,
            envSnapshotHash = envSnapshotHash,
            warnings = deduped
        )
        cache.put(cacheKey, effective)
        return effective
    }

    fun invalidateAll() = cache.invalidateAll()
    fun cacheSize(): Long = cache.estimatedSize()
}
