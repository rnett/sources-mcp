package dev.rnett.sources.mcp.normalization

import org.slf4j.LoggerFactory
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory

@OptIn(ExperimentalPathApi::class)
class ExtractionFlatteningStep : NormalizationStep {
    override val name: String = "Extraction Flattening"

    private val logger = LoggerFactory.getLogger(ExtractionFlatteningStep::class.java)

    override suspend fun appliesTo(context: NormalizationContext): Boolean = true

    override suspend fun apply(context: NormalizationContext): NormalizationContext {
        val entries = Files.list(context.workDir).use { it.toList() }
        if (entries.size != 1 || !entries.single().isDirectory()) return context

        val wrapperDir = entries.single()
        logger.info(
            "Flattening extraction wrapper '{}' for {}",
            wrapperDir.fileName,
            context.packageId.toCoordinates(),
        )

        Files.list(wrapperDir).use { children ->
            children.forEach { child ->
                Files.move(child, context.workDir.resolve(child.fileName))
            }
        }
        wrapperDir.deleteRecursively()
        return context
    }
}
