package dev.rnett.sources.mcp.normalization

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class VcsBlacklistStep : NormalizationStep {
    override val name: String = "VCS Blacklist"

    override suspend fun appliesTo(context: NormalizationContext): Boolean =
        context.provenance == ProvenanceKind.VCS

    override suspend fun apply(context: NormalizationContext): NormalizationContext {
        if (!appliesTo(context)) return context

        val matches = Files.walk(context.workDir).use { paths ->
            paths
                .filter { it != context.workDir }
                .filter(::isBlacklisted)
                .sorted(Comparator.reverseOrder())
                .toList()
        }
        matches.forEach(::deleteEntry)
        return context
    }

    private fun isBlacklisted(path: Path): Boolean {
        val name = path.fileName.toString()
        return if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            name in blacklistedDirectories
        } else {
            name in blacklistedLockfiles
        }
    }

    private fun deleteEntry(path: Path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            path.deleteRecursively()
        } else {
            Files.delete(path)
        }
    }

    private companion object {
        val blacklistedDirectories = setOf(
            "docs", "site", "website", "gh-pages", "doc", "man",
            "examples", "demo", "samples", "playground", "tutorial",
            "test-data", "__snapshots__", "fixtures", "mocks",
            "scripts", "tools", "maintenance", "tasks",
            "design", "assets", "images", "ui", "figma",
        )

        val blacklistedLockfiles = setOf(
            "package-lock.json", "yarn.lock", "pnpm-lock.yaml",
            "Cargo.lock", "Gemfile.lock", "poetry.lock",
        )
    }
}
