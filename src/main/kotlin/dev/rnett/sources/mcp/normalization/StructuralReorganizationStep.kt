package dev.rnett.sources.mcp.normalization

import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

class StructuralReorganizationStep : NormalizationStep {
    override val name: String = "Structural Reorganization"

    override suspend fun appliesTo(context: NormalizationContext): Boolean =
        context.ecosystem == Ecosystem.JVM

    override suspend fun apply(context: NormalizationContext): NormalizationContext {
        if (!appliesTo(context)) return context

        val sourceRoots = sourceLanguages
            .map { context.workDir.resolve("src/main/$it") }
            .filter { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
        if (sourceRoots.isEmpty()) return context

        sourceRoots.forEach { sourceRoot ->
            moveDirectoryContents(sourceRoot, context.workDir)
            Files.delete(sourceRoot)
        }
        deleteIfEmpty(context.workDir.resolve("src/main"))
        deleteIfEmpty(context.workDir.resolve("src"))
        return context
    }

    private fun moveDirectoryContents(source: Path, destination: Path) {
        Files.list(source).use { children ->
            children.forEach { child -> moveEntry(child, destination.resolve(child.fileName)) }
        }
    }

    private fun moveEntry(source: Path, destination: Path) {
        if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) &&
            Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS)
        ) {
            moveDirectoryContents(source, destination)
            Files.delete(source)
            return
        }
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw FileAlreadyExistsException(destination.fileName.toString())
        }
        Files.move(source, destination)
    }

    private fun deleteIfEmpty(directory: Path) {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return
        val isEmpty = Files.list(directory).use { children -> children.findAny().isEmpty }
        if (isEmpty) Files.delete(directory)
    }

    private companion object {
        val sourceLanguages = listOf("java", "kotlin", "scala", "clojure")
    }
}
