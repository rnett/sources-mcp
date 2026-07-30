package dev.rnett.sources.mcp

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import java.nio.file.Files
import java.nio.file.Path

class DebugSuffixTest {
    private fun createTempDir(prefix: String): Path =
        Files.createTempDirectory(prefix)
    
    private fun Path.writeSafe(text: String) {
        Files.createDirectories(this.parent)
        Files.writeString(this, text)
    }

    @Test
    fun `debug suffix rename`() = runTest {
        val commonDir = createTempDir("common").apply {
            resolve("src/commonMain/Actuals.kt").writeSafe("expect declaration")
        }
        val platformDir = createTempDir("platform").apply {
            resolve("src/jvmMain/Actuals.kt").writeSafe("actual implementation")
        }
        val common = ViewDependency("ns", "lib", "Maven", "ns", "lib", "1.0")
        val platform = ViewDependency("ns", "lib-jvm", "Maven", "ns", "lib-jvm", "1.0")
        val calc = ContentDedupCalculator(BoundedLruCache(10))
        val result = calc.calculate(common, platform, "jvm", commonDir, platformDir)
        assertEquals(0, result.exclusions.size, "Should have no exclusions")
        assertEquals(1, result.suffixRenames.size, "Should have 1 suffix rename")
    }
}
