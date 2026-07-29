package dev.rnett.sources.mcp.normalization

import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class GlobalPruningStep : NormalizationStep {
    override val name: String = "Global Pruning"

    private val logger = LoggerFactory.getLogger(GlobalPruningStep::class.java)

    override suspend fun appliesTo(context: NormalizationContext): Boolean = true

    override suspend fun apply(context: NormalizationContext): NormalizationContext {
        val pathsToDelete = Files.walk(context.workDir).use { paths ->
            paths
                .filter { it != context.workDir && shouldDelete(it) }
                .sorted(compareByDescending<Path> { it.nameCount })
                .toList()
        }

        pathsToDelete.forEach { path ->
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                logger.debug("Pruning '{}' for {}", path.fileName, context.packageId.toCoordinates())
                path.deleteRecursively()
            }
        }

        return context
    }

    private fun shouldDelete(path: Path): Boolean {
        val name = path.fileName.toString()
        val isDirectory = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)

        return (isDirectory && name in directoryNames) ||
            name in directNames ||
            (!isDirectory && fileSuffixes.any(name::endsWith))
    }

    private companion object {
        val directoryNames = setOf(
            ".git",
            ".svn",
            ".hg",
            ".idea",
            ".vscode",
            ".github",
            ".circleci",
            ".husky",
            "gradle",
            ".mvn",
            ".bsp",
            ".kotlin",
            "node_modules",
            "venv",
            ".venv",
            ".env",
            ".tox",
            "__pycache__",
            "vendor",
            "coverage",
            "htmlcov",
            "test-results",
            ".pytest_cache",
        )

        val directNames = setOf(
            ".gitlab-ci.yml",
            "gradlew",
            "gradlew.bat",
            "mvnw",
            "mvnw.cmd",
            ".eslintcache",
        )

        val fileSuffixes = setOf(
            ".iml",
            ".ipr",
            ".class",
            ".jar",
            ".o",
            ".obj",
            ".pyc",
            ".pyo",
            ".pyd",
            ".so",
            ".dll",
            ".dylib",
            ".min.js",
            ".min.css",
            ".map",
            ".png",
            ".jpg",
            ".jpeg",
            ".gif",
            ".webp",
            ".svg",
            ".ico",
            ".ttf",
            ".woff",
            ".woff2",
            ".eot",
            ".mp3",
            ".mp4",
            ".wav",
            ".avi",
        )
    }
}
