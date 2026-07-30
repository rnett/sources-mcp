package dev.rnett.sources.mcp

import java.nio.file.Path

/** Describes how one normalized CAS artifact is exposed in a session view. */
sealed interface ArtifactLinkPlan {
    val dependency: ViewDependency
    val casPath: Path

    /** Uses the existing whole-directory link fast path. */
    data class FullDirectory(
        override val dependency: ViewDependency,
        override val casPath: Path,
    ) : ArtifactLinkPlan

    /** Materializes retained files individually so exclusions can be omitted. */
    data class ConstructedDirectory(
        override val dependency: ViewDependency,
        override val casPath: Path,
        val exclusions: Set<String>,
        val suffixRenames: Map<String, String>,
    ) : ArtifactLinkPlan
}
