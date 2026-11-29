package dev.rnett.sources.mcp.normalization

import dev.rnett.sources.mcp.BoundedLruCache
import dev.rnett.sources.mcp.ContentDedupCalculator
import dev.rnett.sources.mcp.ViewDependency
import dev.rnett.sources.mcp.generateSuffixedName
import dev.rnett.sources.mcp.KmpPlatformSuffixes
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import org.ossreviewtoolkit.model.Identifier
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MonorepoKmpIsolationTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun kmpDedupMetadataExactContentMapWithNormV1KeyNoSuffixLeakage() = runTest {
        // Simulate KMP common + three platform artifacts: jvm, js, wasmWasi
        val calculator = ContentDedupCalculator(BoundedLruCache(maxMaxEntries = 100))
        val commonCasKey = "norm-v1-common-abc123"
        val jvmCasKey = "norm-v1-platform-jvm-def456"
        val jsCasKey = "norm-v1-platform-js-ghi789"
        val wasmCasKey = "norm-v1-platform-wasm-jkl012"

        val commonDir = tempDir.resolve("common-cas").apply { createDirectories() }
        val jvmDir = tempDir.resolve("jvm-cas").apply { createDirectories() }
        val jsDir = tempDir.resolve("js-cas").apply { createDirectories() }
        val wasmDir = tempDir.resolve("wasm-cas").apply { createDirectories() }

        // Common artifact files
        writeFile(commonDir, "src/commonMain/Shared.kt", "shared content")
        writeFile(commonDir, "src/commonMain/Expect.kt", "expect class Foo")
        writeFile(commonDir, "src/commonMain/UniqueCommon.kt", "common only")

        // JVM platform: identical Shared.kt (should be excluded), different Expect.kt (suffix), unique platform file
        writeFile(jvmDir, "src/jvmMain/Shared.kt", "shared content") // identical -> exclusion
        writeFile(jvmDir, "src/jvmMain/Expect.kt", "actual class Foo jvm") // same basename different content -> suffix
        writeFile(jvmDir, "src/jvmMain/JvmOnly.kt", "jvm only") // unique -> keep

        // JS platform: identical Shared.kt -> exclusion, different Expect.kt -> suffix
        writeFile(jsDir, "src/jsMain/Shared.kt", "shared content")
        writeFile(jsDir, "src/jsMain/Expect.kt", "actual class Foo js")
        writeFile(jsDir, "src/jsMain/JsOnly.kt", "js only")

        // WASM platform: identical Shared.kt -> exclusion, identical UniqueCommon? no, unique
        writeFile(wasmDir, "src/wasmWasiMain/Shared.kt", "shared content")
        writeFile(wasmDir, "src/wasmWasiMain/Expect.kt", "actual class Foo wasm")
        writeFile(wasmDir, "src/wasmWasiMain/WasmOnly.kt", "wasm only")

        val commonDep = viewDep("org.example", "library", commonCasKey)
        val jvmDep = viewDep("org.example", "library-jvm", jvmCasKey)
        val jsDep = viewDep("org.example", "library-js", jsCasKey)
        val wasmDep = viewDep("org.example", "library-wasm-js", wasmCasKey)

        // Verify KMP suffix gate
        assertTrue(KmpPlatformSuffixes.hasAnyPlatformSuffix(listOf(jvmDep.name, jsDep.name, wasmDep.name)))
        assertEquals("jvm", KmpPlatformSuffixes.extractPlatformLabel(jvmDep.name))
        assertEquals("js", KmpPlatformSuffixes.extractPlatformLabel(jsDep.name))
        assertEquals("wasm-js", KmpPlatformSuffixes.extractPlatformLabel(wasmDep.name))
        // Ensure longest-match: wasm-js not js
        assertEquals("wasm-js", KmpPlatformSuffixes.extractPlatformLabel("library-wasm-js"))

        val jvmResult = calculator.calculate(commonDep, jvmDep, "jvm", commonDir, jvmDir)
        val jsResult = calculator.calculate(commonDep, jsDep, "js", commonDir, jsDir)
        val wasmResult = calculator.calculate(commonDep, wasmDep, "wasm-js", commonDir, wasmDir)

        // Exact content map assertions per platform
        // JVM: 1 exclusion (Shared.kt), 1 suffix (Expect.kt)
        assertEquals(1, jvmResult.exclusions.size, "jvm exclusions should be exactly 1")
        assertTrue(jvmResult.exclusions.any { it.relativePath.endsWith("Shared.kt") })
        assertEquals(jvmCasKey, jvmResult.exclusions.first().casKey)
        assertTrue(jvmResult.exclusions.first().casKey.startsWith("norm-v1-"), "casKey must have norm-v1- prefix")
        assertEquals(1, jvmResult.suffixRenames.size, "jvm suffixRenames should be exactly 1")
        assertEquals("jvm", jvmResult.suffixRenames.first().platformLabel)
        assertEquals("src/jvmMain/Expect.jvm.kt", jvmResult.suffixRenames.first().suffixedName)

        // JS
        assertEquals(1, jsResult.exclusions.size)
        assertEquals(1, jsResult.suffixRenames.size)
        assertEquals("js", jsResult.suffixRenames.first().platformLabel)
        assertTrue(jsResult.suffixRenames.first().suffixedName.endsWith(".js.kt"))

        // WASM
        assertEquals(1, wasmResult.exclusions.size)
        assertEquals(1, wasmResult.suffixRenames.size)
        assertEquals("wasm-js", wasmResult.suffixRenames.first().platformLabel)
        assertTrue(wasmResult.suffixRenames.first().suffixedName.contains("wasm-js"))

        // No suffix leakage: ensure common files are not suffixed, and platform-only files not in dedup
        listOf(jvmResult, jsResult, wasmResult).forEach { result ->
            assertFalse(result.exclusions.any { it.relativePath.contains("JvmOnly") || it.relativePath.contains("JsOnly") || it.relativePath.contains("WasmOnly") }, "unique platform files should not be excluded")
            assertFalse(result.suffixRenames.any { it.originalPath.contains("JvmOnly") || it.originalPath.contains("UniqueCommon") }, "unique files should not be suffixed")
            // Suffix leakage check: suffixed names must contain exactly the platform label, not other labels
            result.suffixRenames.forEach { rename ->
                assertFalse(rename.suffixedName.contains("jvm") && rename.platformLabel != "jvm" && rename.platformLabel != "wasm-js")
                assertTrue(rename.casKey.startsWith("norm-v1-"))
            }
        }

        // Content map exact: JvmOnly not excluded nor renamed -> implicit keep
        assertEquals(0, jvmResult.exclusions.count { it.relativePath.contains("JvmOnly") })
        assertEquals(0, jvmResult.suffixRenames.count { it.originalPath.contains("JvmOnly") })
    }

    @Test
    fun monorepoIsolationPreservesKmpSubdirectoryStructure() = runTest {
        val step = MonorepoIsolationStep()
        // Simulate monorepo with KMP package at packages/lib
        tempDir.resolve("README.md").writeText("monorepo")
        tempDir.resolve("packages/lib/src/commonMain/Shared.kt").apply { parent.createDirectories(); writeText("shared") }
        tempDir.resolve("packages/lib/build.gradle").apply { parent.createDirectories(); writeText("kmp") }
        tempDir.resolve("packages/other/src/Main.kt").apply { parent.createDirectories(); writeText("other") }
        val ctx = NormalizationContext(
            workDir = tempDir,
            packageId = Identifier("Maven", "org.example", "library", "1.0.0"),
            ecosystem = Ecosystem.JVM,
            provenance = ProvenanceKind.VCS,
            vcsSubdirectory = "packages/lib",
        )
        step.apply(ctx)
        assertTrue(tempDir.resolve("src/commonMain/Shared.kt").exists(), "KMP common source should be isolated")
        assertTrue(tempDir.resolve("build.gradle").exists())
        assertFalse(tempDir.resolve("packages").exists(), "monorepo root should be removed")
        assertFalse(tempDir.resolve("README.md").exists())
    }

    @Test
    fun dedupGenerateSuffixedNameNoLeakageForExtensionlessAndMultiDot() {
        assertEquals("README.ios-arm64", generateSuffixedName("README", "ios-arm64"))
        assertEquals("Actuals.test.jvm.kt", generateSuffixedName("Actuals.test.kt", "jvm"))
        assertEquals("Config.linux-x64.sh", generateSuffixedName("Config.sh", "linux-x64"))
        // Hyphenated label preserved, no truncation
        assertEquals("Utils.wasm-js.kt", generateSuffixedName("Utils.kt", "wasm-js"))
        // Ensure no suffix leakage: jvm label does not appear in js suffixed name
        val jsSuffixed = generateSuffixedName("Expect.kt", "js")
        assertTrue(jsSuffixed == "Expect.js.kt")
        assertFalse(jsSuffixed.contains("jvm"))
    }

    private fun writeFile(root: Path, relative: String, content: String) {
        val p = root.resolve(relative)
        Files.createDirectories(p.parent)
        p.writeText(content)
    }

    private fun viewDep(namespace: String, name: String, casKey: String): ViewDependency =
        ViewDependency(
            id = "$namespace:$name:1.0.0",
            casKey = casKey,
            ecosystem = "Maven",
            namespace = namespace,
            name = name,
            version = "1.0.0",
        )
}
