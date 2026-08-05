package dev.rnett.sources.mcp

import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Validates that [content] is a nonblank absolute local path of at most 4096 characters that is not a
 * UNC path, following the exact ordered contract shared by `read_dependency_sources` and
 * `check_dependencies`. Validation is path-free: it performs no filesystem access.
 *
 * The ordered error messages are exact:
 * 1. `projectRoot exceeds 4096 characters` when the input exceeds 4096 characters;
 * 2. `projectRoot must be an absolute path` when the input is not absolute or is unparseable;
 * 3. `projectRoot must be a local path (UNC paths are not supported)` when the input is a UNC path.
 *
 * @throws ProjectRootValidationException when validation fails.
 */
internal fun validateProjectRoot(content: String): Path {
    if (content.length > 4096) {
        throw ProjectRootValidationException("projectRoot exceeds 4096 characters")
    }

    val path = try {
        Path.of(content)
    } catch (_: InvalidPathException) {
        throw ProjectRootValidationException("projectRoot must be an absolute path")
    }
    val isUnc = content.startsWith("\\\\") || content.startsWith("//") ||
        path.root?.toString()?.let { it.startsWith("\\\\") || it.startsWith("//") } == true

    if (!path.isAbsolute && !isUnc) {
        throw ProjectRootValidationException("projectRoot must be an absolute path")
    }
    if (isUnc) {
        throw ProjectRootValidationException("projectRoot must be a local path (UNC paths are not supported)")
    }
    return path.normalize()
}

/** Thrown by [validateProjectRoot] for the exact ordered validation contract. */
internal class ProjectRootValidationException(message: String) : IllegalArgumentException(message)
