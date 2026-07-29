package dev.rnett.sources.mcp.normalization

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists

@OptIn(ExperimentalPathApi::class)
class TargetedPruningStep : NormalizationStep {
    override val name: String = "Targeted Pruning"

    override suspend fun appliesTo(context: NormalizationContext): Boolean = true

    override suspend fun apply(context: NormalizationContext): NormalizationContext {
        when (context.ecosystem) {
            Ecosystem.NPM -> pruneNpm(context.workDir)
            Ecosystem.PYTHON -> prunePython(context.workDir)
            Ecosystem.JVM -> deleteRootEntries(context.workDir, "build", "out", "target", "bin", "classes")
            Ecosystem.CARGO -> deleteRootEntries(context.workDir, "target", "Cargo.lock")
            Ecosystem.GO -> deleteRootEntries(context.workDir, "bin", "obj", "vendor")
            Ecosystem.UNKNOWN -> Unit
        }
        return context
    }

    private fun pruneNpm(workDir: Path) {
        if (workDir.resolve("src").exists() || workDir.resolve("tsconfig.json").exists()) {
            deleteRootEntries(workDir, "dist", "lib", "build", "out")
        }
    }

    private fun prunePython(workDir: Path) {
        deleteRootEntries(workDir, "build", "dist", ".eggs")
        val matches = Files.walk(workDir).use { paths ->
            paths
                .filter { it != workDir }
                .filter { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
                .filter {
                    val name = it.fileName.toString()
                    name.endsWith(".egg-info") || name.endsWith(".egg") || name.endsWith(".dist-info")
                }
                .sorted(Comparator.reverseOrder())
                .toList()
        }
        matches.forEach(::deleteEntry)
    }

    private fun deleteRootEntries(workDir: Path, vararg names: String) {
        names.forEach { deleteEntry(workDir.resolve(it)) }
    }

    private fun deleteEntry(path: Path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            path.deleteRecursively()
        } else {
            Files.delete(path)
        }
    }
}
