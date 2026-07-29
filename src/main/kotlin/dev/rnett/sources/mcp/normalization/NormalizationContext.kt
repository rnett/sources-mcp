package dev.rnett.sources.mcp.normalization

import org.ossreviewtoolkit.model.Identifier
import java.nio.file.Path

data class NormalizationContext(
    val workDir: Path,
    val packageId: Identifier,
    val ecosystem: Ecosystem,
    val provenance: ProvenanceKind,
    val vcsSubdirectory: String?,
)
