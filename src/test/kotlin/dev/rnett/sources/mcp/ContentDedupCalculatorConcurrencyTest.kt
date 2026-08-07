package dev.rnett.sources.mcp

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertTrue

class ContentDedupCalculatorConcurrencyTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `hashing concurrency is bounded for both CAS tree walks`() = runTest {
        val commonDir = tempDir.resolve("common").also { it.createDirectories() }
        val platformDir = tempDir.resolve("platform").also { it.createDirectories() }
        repeat(16) { index ->
            commonDir.resolve("Common$index.kt").writeText("common-$index")
            platformDir.resolve("Platform$index.kt").writeText("platform-$index")
        }

        val calculator = ContentDedupCalculator(BoundedLruCache(maxMaxEntries = 100))
        val originalHashFn = calculator.hashFn
        val commonInFlight = AtomicInteger(0)
        val commonMaxConcurrent = AtomicInteger(0)
        val platformInFlight = AtomicInteger(0)
        val platformMaxConcurrent = AtomicInteger(0)
        calculator.hashFn = { file ->
            val (inFlight, maxConcurrent) = if (file.startsWith(commonDir)) {
                commonInFlight to commonMaxConcurrent
            } else {
                platformInFlight to platformMaxConcurrent
            }
            val current = inFlight.incrementAndGet()
            maxConcurrent.updateAndGet { maxOf(it, current) }
            try {
                delay(50)
                originalHashFn(file)
            } finally {
                inFlight.decrementAndGet()
            }
        }

        calculator.calculate(
            common = makeViewDependency("common", "common-key"),
            platform = makeViewDependency("platform", "platform-key"),
            platformLabel = "jvm",
            commonCasDir = commonDir,
            platformCasDir = platformDir,
        )

        assertBoundedOverlap("walkCasTree", commonMaxConcurrent.get())
        assertBoundedOverlap("processPlatformFiles", platformMaxConcurrent.get())
    }

    private fun assertBoundedOverlap(operation: String, peak: Int) {
        assertTrue(peak <= 8, "$operation exceeded the hashing parallelism limit: peak was $peak")
        assertTrue(peak > 1, "$operation did not hash concurrently: peak was $peak")
    }

    private fun makeViewDependency(name: String, casKey: String) = ViewDependency(
        id = "org.example:$name:1.0.0",
        casKey = casKey,
        ecosystem = "Maven",
        namespace = "org.example",
        name = name,
        version = "1.0.0",
    )
}
