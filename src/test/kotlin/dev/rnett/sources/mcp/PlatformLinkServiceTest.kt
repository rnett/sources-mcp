package dev.rnett.sources.mcp

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlatformLinkServiceTest {

    @TempDir
    lateinit var tempDir: Path

    private val service = PlatformLinkService()

    private fun dep(name: String) = ViewDependency(
        id = "Maven:com.example:$name:1.0.0",
        casKey = "cas/$name",
        ecosystem = "Maven",
        namespace = "com.example",
        name = name,
        version = "1.0.0",
    )

    @Test
    fun testMaterializeFullDirectoryCreatesLinkAndExposesTargetFile() = runTest {
        // FullDirectory materialization exercises the subprocess/junction path on Windows (`mklink /J` via waitFor).
        val casPath = tempDir.resolve("cas-full").also { it.createDirectories() }
        casPath.resolve("File.kt").writeText("content-full")
        val plan = ArtifactLinkPlan.FullDirectory(dep("full-lib"), casPath)
        val sourcesDir = tempDir.resolve("sources").also { it.createDirectories() }

        service.materializeArtifactInternal(plan, sourcesDir)

        val linkDir = sourcesDir.resolve("Maven/com.example/full-lib/1.0.0")
        assertTrue(linkDir.exists(), "Link directory must be created for a FullDirectory plan")
        assertTrue(linkDir.resolve("File.kt").exists(), "Target file must be reachable through the link")
        assertEquals("content-full", linkDir.resolve("File.kt").readText())
    }

    @Test
    fun testMaterializeConstructedDirectoryCopiesOrSymlinksEachFile() = runTest {
        // The constructed-directory path walks the CAS on Dispatchers.IO and per-file links (copy fallback).
        val casPath = tempDir.resolve("cas-constructed").also { it.createDirectories() }
        casPath.resolve("A.txt").writeText("alpha")
        casPath.resolve("sub").createDirectories()
        casPath.resolve("sub/B.txt").writeText("beta")
        val plan = ArtifactLinkPlan.ConstructedDirectory(
            dependency = dep("constructed-lib"),
            casPath = casPath,
            exclusions = emptySet(),
            suffixRenames = emptyMap(),
        )
        val sourcesDir = tempDir.resolve("sources").also { it.createDirectories() }

        service.materializeArtifactInternal(plan, sourcesDir)

        val linkDir = sourcesDir.resolve("Maven/com.example/constructed-lib/1.0.0")
        assertTrue(linkDir.resolve("A.txt").exists(), "Retained file must be linked or copied")
        assertTrue(linkDir.resolve("sub/B.txt").exists(), "Nested file must be linked or copied")
        assertEquals("alpha", linkDir.resolve("A.txt").readText())
    }

    @Test
    fun testMaterializeConstructedDirectoryOmitsExcludedFiles() = runTest {
        val casPath = tempDir.resolve("cas-excl").also { it.createDirectories() }
        casPath.resolve("Keep.txt").writeText("keep")
        casPath.resolve("Drop.txt").writeText("drop")
        val plan = ArtifactLinkPlan.ConstructedDirectory(
            dependency = dep("excl-lib"),
            casPath = casPath,
            exclusions = setOf("Drop.txt"),
            suffixRenames = emptyMap(),
        )
        val sourcesDir = tempDir.resolve("sources").also { it.createDirectories() }

        service.materializeArtifactInternal(plan, sourcesDir)

        val linkDir = sourcesDir.resolve("Maven/com.example/excl-lib/1.0.0")
        assertTrue(linkDir.resolve("Keep.txt").exists())
        assertFalse(linkDir.resolve("Drop.txt").exists(), "Excluded file must not be linked")
    }

    @Test
    fun testMaterializeFnHookIsInvokedAndDelegates() = runTest {
        val casPath = tempDir.resolve("cas-hook").also { it.createDirectories() }
        casPath.resolve("File.kt").writeText("hook-content")
        val plan = ArtifactLinkPlan.FullDirectory(dep("hook-lib"), casPath)
        val sourcesDir = tempDir.resolve("sources-hook").also { it.createDirectories() }

        val invoked = mutableListOf<ArtifactLinkPlan>()
        val original = service.materializeFn
        service.materializeFn = { p, dir ->
            invoked += p
            original(p, dir)
        }

        service.materializeFn(plan, sourcesDir)

        assertEquals(1, invoked.size, "The injectable materializeFn hook must be invoked")
        assertEquals(plan, invoked.single())
        assertTrue(sourcesDir.resolve("Maven/com.example/hook-lib/1.0.0/File.kt").exists())
    }

    @Test
    fun testCleanupPartialLinkRemovesPartialArtifactDir() = runTest {
        val sourcesDir = tempDir.resolve("sources").also { it.createDirectories() }
        val linkDir = sourcesDir.resolve("Maven/com.example/partial-lib/1.0.0")
        linkDir.createDirectories()
        linkDir.resolve("Partial.kt").writeText("partial")

        assertTrue(linkDir.exists(), "Precondition: partial link dir exists")
        service.cleanupPartialLink(dep("partial-lib"), sourcesDir)

        assertFalse(linkDir.exists(), "Partial link directory must be removed")
    }

    @Test
    fun testManifestDependencyCopiesDedupMetadataForConstructedDirectory() {
        val plan = ArtifactLinkPlan.ConstructedDirectory(
            dependency = dep("dedup-lib"),
            casPath = tempDir.resolve("cas"),
            exclusions = setOf("a/b.txt"),
            suffixRenames = mapOf("c.txt" to "c-jvm.txt"),
        )
        val manifestDep = service.manifestDependency(plan)
        assertEquals("dedup-lib", manifestDep.name)
        assertEquals(setOf("a/b.txt"), manifestDep.dedup?.excludedFiles)
        assertEquals(mapOf("c.txt" to "c-jvm.txt"), manifestDep.dedup?.renamedFiles)
    }
}
