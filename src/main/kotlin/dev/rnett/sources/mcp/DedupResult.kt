package dev.rnett.sources.mcp

import java.security.MessageDigest

/**
 * Identifies a file within a platform artifact that should be excluded because its content
 * matches some file in the common artifact (byte-for-byte identical).
 *
 * @param casKey The normalized CAS key of the platform artifact containing this file.
 * @param relativePath The path of the file relative to the root of the platform artifact's
 *   normalized CAS tree.
 */
data class ExclusionEntry(
    val casKey: String,
    val relativePath: String,
) {
    override fun toString(): String = "ExclusionEntry(casKey=$casKey, path=$relativePath)"
}

/**
 * Identifies a file within a platform artifact that collides by relative path with a common
 * file but differs in content, requiring a platform-suffixed name.
 *
 * @param casKey The normalized CAS key of the platform artifact containing this file.
 * @param originalPath The original relative path within the platform artifact.
 * @param suffixedName The platform-suffixed name that will be exposed in the session view.
 * @param platformLabel The KMP platform label (e.g., `"jvm"`, `"wasm-js"`) used for suffixing.
 */
data class SuffixRenameEntry(
    val casKey: String,
    val originalPath: String,
    val suffixedName: String,
    val platformLabel: String,
) {
    override fun toString(): String =
        "SuffixRenameEntry(casKey=$casKey, original=$originalPath, suffixed=$suffixedName, label=$platformLabel)"
}

/**
 * Immutable result of content-based deduplication between a common artifact and a platform artifact.
 *
 * @param exclusions Files in the platform artifact to exclude entirely (identical content exists
 *   in the common artifact under a different path).
 * @param suffixRenames Files in the platform artifact that share a path with a common file but
 *   differ in content; they must be exposed under a platform-suffixed name.
 */
data class DedupResult(
    val exclusions: Set<ExclusionEntry>,
    val suffixRenames: Set<SuffixRenameEntry>,
) {
    companion object {
        val EMPTY = DedupResult(emptySet(), emptySet())
    }
}

/**
 * Computes the SHA-256 digest of a file's bytes.
 *
 * @param filePath Absolute path to the file to hash.
 * @return Hex-encoded SHA-256 digest string.
 */
fun sha256Hex(filePath: java.nio.file.Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val hash = filePath.toFile().inputStream().use { input ->
        digest.digest(input.readBytes())
    }
    return hash.joinToString("") { "%02x".format(it) }
}
