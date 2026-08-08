package dev.rnett.sources.mcp

import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Maximum length in characters of a `projectRoot` string, per the manifest-deserialization safety
 * contract (`MAX_PROJECT_ROOT_LENGTH` in the read-sources spec).
 */
internal const val MAX_PROJECT_ROOT_LENGTH = 4096

/**
 * Returns true when [raw] starts with a UNC path prefix (`\\` or `//`).
 *
 * This is the shared raw-string predicate used by every manifest-safety path before any `Path.of`
 * or `resolve` construction: [validateProjectRoot], `SourcesViewService.scanViewManifests`, and
 * `CasGarbageCollector.referencedChildName`. Operating on the raw string is intentional — no Path
 * is built from attacker-controlled input before the prefix is rejected.
 */
internal fun isUncPathPrefix(raw: String): Boolean =
    raw.startsWith("\\\\") || raw.startsWith("//")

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
    if (content.length > MAX_PROJECT_ROOT_LENGTH) {
        throw ProjectRootValidationException.TooLong()
    }

    val path = try {
        Path.of(content)
    } catch (_: InvalidPathException) {
        throw ProjectRootValidationException.NotAbsolute()
    }
    val isUnc = isUncPathPrefix(content) ||
        path.root?.toString()?.let { isUncPathPrefix(it) } == true

    if (!path.isAbsolute && !isUnc) {
        throw ProjectRootValidationException.NotAbsolute()
    }
    if (isUnc) {
        throw ProjectRootValidationException.UncUnsupported()
    }
    return path.normalize()
}

/** Thrown by [validateProjectRoot] for the exact ordered validation contract. */
internal sealed class ProjectRootValidationException(message: String) : IllegalArgumentException(message) {
    class TooLong : ProjectRootValidationException("projectRoot exceeds 4096 characters")
    class NotAbsolute : ProjectRootValidationException("projectRoot must be an absolute path")
    class UncUnsupported :
        ProjectRootValidationException("projectRoot must be a local path (UNC paths are not supported)")
}
