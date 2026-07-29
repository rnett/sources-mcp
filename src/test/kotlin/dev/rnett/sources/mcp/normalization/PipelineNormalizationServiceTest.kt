package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Identifier
import java.nio.file.Path
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PipelineNormalizationServiceTest {
    @TempDir
    lateinit var tempDir: Path

    private val packageId = Identifier("Maven", "dev.rnett", "example", "1.0.0")

    @Test
    fun appliesOnlySelectedStepsInOrder() = runTest {
        val calls = mutableListOf<String>()
        val skipped = recordingStep("skipped", applies = false, calls)
        val first = recordingStep("first", applies = true, calls)
        val second = recordingStep("second", applies = true, calls)
        val service = PipelineNormalizationService(skipped, first, second)

        val result = service.normalize(
            workDir = tempDir,
            packageId = packageId,
            provenance = ProvenanceKind.ARTIFACT,
            ecosystem = Ecosystem.JVM,
        )

        assertEquals(tempDir, result)
        assertEquals(listOf("applies:skipped", "applies:first", "apply:first", "applies:second", "apply:second"), calls)
    }

    @Test
    fun updatedContextIsPassedToLaterSteps() = runTest {
        val detector = object : NormalizationStep {
            override val name = "Detector"

            override suspend fun appliesTo(context: NormalizationContext) = true

            override suspend fun apply(context: NormalizationContext) = context.copy(ecosystem = Ecosystem.NPM)
        }
        var observedEcosystem = Ecosystem.UNKNOWN
        val observer = object : NormalizationStep {
            override val name = "Observer"

            override suspend fun appliesTo(context: NormalizationContext): Boolean {
                observedEcosystem = context.ecosystem
                return false
            }

            override suspend fun apply(context: NormalizationContext) = context
        }

        PipelineNormalizationService(detector, observer).normalize(
            workDir = tempDir,
            packageId = packageId,
            provenance = ProvenanceKind.ARTIFACT,
            ecosystem = Ecosystem.UNKNOWN,
        )

        assertEquals(Ecosystem.NPM, observedEcosystem, "Later steps should receive context updates from earlier steps")
    }

    @Test
    fun failedStepRestoresOriginalDirectoryTree() = runTest {
        val originalFile = tempDir.resolve("original.txt")
        originalFile.writeText("original")
        val mutatingStep = object : NormalizationStep {
            override val name = "Mutating"

            override suspend fun appliesTo(context: NormalizationContext) = true

            override suspend fun apply(context: NormalizationContext): NormalizationContext {
                originalFile.deleteExisting()
                context.workDir.resolve("added.txt").writeText("added")
                return context
            }
        }
        val failingStep = object : NormalizationStep {
            override val name = "Failing"

            override suspend fun appliesTo(context: NormalizationContext) = true

            override suspend fun apply(context: NormalizationContext): NormalizationContext {
                error("boom")
            }
        }
        val service = PipelineNormalizationService(mutatingStep, failingStep)

        val exception = assertFailsWith<IllegalStateException> {
            service.normalize(
                workDir = tempDir,
                packageId = packageId,
                provenance = ProvenanceKind.VCS,
                ecosystem = Ecosystem.JVM,
                vcsSubdirectory = "module",
            )
        }

        assertEquals("Normalization step 'Failing' failed for Maven:dev.rnett:example:1.0.0", exception.message)
        assertEquals("original", originalFile.readText())
        assertFalse(tempDir.resolve("added.txt").exists(), "Files created before failure should be rolled back")
    }

    @Test
    fun cancellationIsRethrownAndBackupCleaned() = runTest {
        val blockingStep = object : NormalizationStep {
            override val name = "Blocking"

            override suspend fun appliesTo(context: NormalizationContext) = true

            override suspend fun apply(context: NormalizationContext): NormalizationContext {
                while (isActive) yield()
                error("unreachable")
            }
        }
        val service = PipelineNormalizationService(blockingStep)

        val job = launch {
            service.normalize(
                workDir = tempDir,
                packageId = packageId,
                provenance = ProvenanceKind.ARTIFACT,
                ecosystem = Ecosystem.JVM,
            )
        }

        advanceUntilIdle()
        job.cancel()
        job.join()
        assertFalse(tempDir.resolve("backup").exists(), "No unexpected backup should remain")
    }

    @Test
    fun stepThrowingInAppliesToPropagatesAsIllegalStateException() = runTest {
        val badStep = object : NormalizationStep {
            override val name = "Bad"

            override suspend fun appliesTo(context: NormalizationContext): Boolean {
                error("boom in appliesTo")
            }

            override suspend fun apply(context: NormalizationContext): NormalizationContext = context
        }
        val service = PipelineNormalizationService(badStep)

        val exception = assertFailsWith<IllegalStateException> {
            service.normalize(
                workDir = tempDir,
                packageId = packageId,
                provenance = ProvenanceKind.ARTIFACT,
                ecosystem = Ecosystem.JVM,
            )
        }

        assertTrue(exception.message!!.contains("Bad"))
    }

    @Test
    fun emptyStepListReturnsWorkDirUnchanged() = runTest {
        val originalFile = tempDir.resolve("original.txt").also { it.writeText("data") }

        val resultPath = PipelineNormalizationService().normalize(
            workDir = tempDir,
            packageId = packageId,
            provenance = ProvenanceKind.ARTIFACT,
            ecosystem = Ecosystem.JVM,
        )

        assertEquals(tempDir, resultPath)
        assertEquals("data", originalFile.readText())
    }
    private fun recordingStep(
        stepName: String,
        applies: Boolean,
        calls: MutableList<String>,
    ) = object : NormalizationStep {
        override val name = stepName

        override suspend fun appliesTo(context: NormalizationContext): Boolean {
            calls += "applies:$name"
            return applies
        }

        override suspend fun apply(context: NormalizationContext): NormalizationContext {
            calls += "apply:$name"
            return context
        }
    }
}
