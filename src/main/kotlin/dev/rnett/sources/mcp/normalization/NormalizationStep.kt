package dev.rnett.sources.mcp.normalization

interface NormalizationStep {
    val name: String

    suspend fun appliesTo(context: NormalizationContext): Boolean

    suspend fun apply(context: NormalizationContext): NormalizationContext
}
