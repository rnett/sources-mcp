package dev.rnett.sources.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists

/** A downloaded source artifact paired with the dependency it satisfies. */
internal data class DownloadedArtifact(
    val dependency: ViewDependency,
    val casPath: Path,
)

/** Subprocess/platform linking primitives preserving the IO dispatcher + timed `destroyForcibly()` contract (Inv #18/#21). */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class PlatformLinkService(
    private val contentDedupCalculator: ContentDedupCalculator = ContentDedupCalculator(BoundedLruCache()),
    private val kmpPairResolver: KmpPairResolver = KmpPairResolver(),
) {
    private val logger = LoggerFactory.getLogger(PlatformLinkService::class.java)

    internal var materializeFn: suspend (ArtifactLinkPlan, Path) -> Unit = { plan, sourcesDir ->
        materializeArtifactInternal(plan, sourcesDir)
    }
    companion object {
        private val isWindows: Boolean = System.getProperty("os.name").lowercase().contains("win")
        private const val WINDOWS_MAX_PATH = 260
        private const val JUNCTION_PATH_WARN_THRESHOLD = 200
    }

    internal suspend fun createArtifactLinkPlans(
        artifacts: List<DownloadedArtifact>,
    ): List<ArtifactLinkPlan> {
        val byId = artifacts.associateBy { it.dependency.id }
        val dedupByPlatformId = mutableMapOf<String, DedupResult>()

        for (pair in kmpPairResolver.resolve(artifacts.map { it.dependency })) {
            val common = byId[pair.common.id] ?: continue
            val platform = byId[pair.platform.id] ?: continue
            val result = try {
                contentDedupCalculator.calculate(
                    common = common.dependency,
                    platform = platform.dependency,
                    platformLabel = pair.platformLabel,
                    commonCasDir = common.casPath,
                    platformCasDir = platform.casPath,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(
                    "Dedup calculation failed for pair ${common.dependency.id} / ${platform.dependency.id}",
                )
                DedupResult.EMPTY
            }
            if (result != DedupResult.EMPTY) {
                val existing = dedupByPlatformId[platform.dependency.id] ?: DedupResult.EMPTY
                dedupByPlatformId[platform.dependency.id] = DedupResult(
                    exclusions = existing.exclusions + result.exclusions,
                    suffixRenames = existing.suffixRenames + result.suffixRenames,
                )
            }
        }

        return artifacts.map { artifact ->
            val result = dedupByPlatformId[artifact.dependency.id]
            if (result == null || result == DedupResult.EMPTY) {
                ArtifactLinkPlan.FullDirectory(artifact.dependency, artifact.casPath)
            } else {
                ArtifactLinkPlan.ConstructedDirectory(
                    dependency = artifact.dependency,
                    casPath = artifact.casPath,
                    exclusions = result.exclusions.mapTo(linkedSetOf()) { it.relativePath },
                    suffixRenames = result.suffixRenames.associate { it.originalPath to it.suffixedName },
                )
            }
        }
    }
    suspend fun cleanupPartialLink(dependency: ViewDependency, sourcesDir: Path) {
        val linkDir = dependencyLinkDir(dependency, sourcesDir)
        runCatching {
            withContext(Dispatchers.IO) {
                if (linkDir.exists()) linkDir.deleteRecursively()
            }
        }.onFailure { failure ->
            logger.warn("Failed to clean partial link state for ${dependency.id}", failure)
        }
    }
    private fun dependencyLinkDir(dependency: ViewDependency, sourcesDir: Path): Path = sourcesDir.resolve(
        "${dependency.ecosystem}/${dependency.namespace}/${dependency.name}/${dependency.version}",
    ).normalize()
    suspend fun materializeArtifactInternal(plan: ArtifactLinkPlan, sourcesDir: Path) {
        val dependency = plan.dependency
        val linkDir = dependencyLinkDir(dependency, sourcesDir)
        withContext(Dispatchers.IO) {
            linkDir.parent.createDirectories()
        }

        when (plan) {
            is ArtifactLinkPlan.FullDirectory -> {
                if (!linkDir.exists()) createLink(linkDir, plan.casPath)
            }
            is ArtifactLinkPlan.ConstructedDirectory -> materializeConstructedDirectory(plan, linkDir)
        }
    }
    private suspend fun materializeConstructedDirectory(
        plan: ArtifactLinkPlan.ConstructedDirectory,
        linkDir: Path,
    ) = withContext(Dispatchers.IO) {
        linkDir.createDirectories()
        Files.walk(plan.casPath).use { paths ->
            paths.filter { Files.isRegularFile(it) }.forEach { sourceFile ->
                val relativePath = plan.casPath.relativize(sourceFile)
                val relativeName = relativePath.toString().replace('\\', '/')
                if (relativeName in plan.exclusions) return@forEach

                val exposedPath = plan.suffixRenames[relativeName]?.let(Path::of) ?: relativePath
                val linkFile = linkDir.resolve(exposedPath)
                linkFile.parent.createDirectories()
                createPerFileLink(linkFile, sourceFile)
            }
        }
    }
    private fun createPerFileLink(linkFile: Path, sourceFile: Path) {
        if (!isWindows) {
            Files.createSymbolicLink(linkFile, sourceFile)
            return
        }

        try {
            Files.createSymbolicLink(linkFile, sourceFile)
        } catch (_: IOException) {
            logger.warn("Per-file symlink unavailable for $linkFile, falling back to copy")
            Files.copy(sourceFile, linkFile, COPY_ATTRIBUTES, REPLACE_EXISTING)
        }
    }
    internal fun manifestDependency(plan: ArtifactLinkPlan): ViewDependency = when (plan) {
        is ArtifactLinkPlan.FullDirectory -> plan.dependency
        is ArtifactLinkPlan.ConstructedDirectory -> plan.dependency.copy(
            dedup = ArtifactDedupMetadata(
                excludedFiles = plan.exclusions,
                renamedFiles = plan.suffixRenames,
            ),
        )
    }
    private suspend fun createLink(linkPath: Path, targetPath: Path) {
        if (isWindows) {
            createJunction(linkPath, targetPath)
        } else {
            withContext(Dispatchers.IO) {
                Files.createSymbolicLink(linkPath, targetPath)
            }
        }
    }
    private suspend fun createJunction(linkPath: Path, targetPath: Path) {
        if (linkPath.exists()) return

        val linkStr = linkPath.toAbsolutePath().normalize().toString()
        val targetStr = targetPath.toAbsolutePath().normalize().toString()
        val linkPathStr = linkPath.fileName.toString()

        if (linkStr.length > JUNCTION_PATH_WARN_THRESHOLD) {
            logger.warn("Junction path ($linkStr) may approach Windows MAX_PATH ($WINDOWS_MAX_PATH chars) limit (${linkStr.length} chars)")
        }

        withContext(Dispatchers.IO) {
            val process = ProcessBuilder("cmd", "/d", "/c", "mklink", "/J", linkStr, targetStr)
                .redirectErrorStream(true)
                .start()

            val exited = process.waitFor(30, TimeUnit.SECONDS)
            if (!exited) {
                process.destroyForcibly()
                throw RuntimeException("mklink /J timed out creating junction for $linkPathStr")
            }
            val exitCode = process.exitValue()
            if (exitCode != 0) {
                val error = process.inputStream.bufferedReader().readText()
                if (!linkPath.exists()) {
                    throw RuntimeException("Failed to create junction for $linkPathStr: $error")
                } else {
                    logger.warn("mklink /J reported non-zero exit code ($exitCode) but junction exists for $linkPathStr. May point to wrong target. Error: $error")
                }
            }
        }
    }
}
