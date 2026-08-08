package dev.rnett.sources.mcp

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class CasGarbageCollectorTest {
    @TempDir
    lateinit var tempDir: Path

    private val now: Instant = Instant.parse("2026-08-03T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val json = Json { prettyPrint = true }

    @Test
    fun testReclaimsAgedUnreferencedEntriesAndRetainsReferencedAndYoungEntries() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        val referenced = agedEntry(env, "referenced")
        val raw = agedEntry(env, "raw-entry")
        val young = env.casDir.resolve("young-entry").also { it.createDirectories() }
        writeManifest(env, "view", listOf("referenced"))

        val result = collector(env).collectGarbage()

        assertEquals(CasGcStatus.RAN, result.status)
        assertTrue(referenced.exists(), "manifest-referenced entry must survive")
        assertTrue(young.exists(), "young unreferenced entry must survive")
        assertFalse(raw.exists(), "aged raw entry follows the normal reclamation rule")
        assertEquals(1, result.candidates)
        assertEquals(1, result.deletedEntries)
    }

    @Test
    fun testSharedEntrySurvivesUntilEveryReferencingManifestIsGone() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        val shared = agedEntry(env, "shared")
        val first = writeManifest(env, "first", listOf("shared"))
        writeManifest(env, "second", listOf("shared"))

        collector(env).collectGarbage()
        assertTrue(shared.exists())
        first.deleteRecursively()
        collector(env).collectGarbage()
        assertTrue(shared.exists())
        env.viewsDir.resolve("second").deleteRecursively()
        collector(env).collectGarbage()
        assertFalse(shared.exists())
    }

    @Test
    fun testUnreadableOversizedAndUnclassifiableManifestsAbortBeforeDeletion() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        val candidate = agedEntry(env, "must-survive")
        val view = env.viewsDir.resolve("view").also { it.createDirectories() }
        val manifest = view.resolve("manifest.json")

        manifest.writeText("not json")
        assertEquals(CasGcStatus.ABORTED_MANIFEST, collector(env).collectGarbage().status)
        assertTrue(candidate.exists())

        manifest.writeText("x".repeat(101))
        assertEquals(
            CasGcStatus.ABORTED_MANIFEST,
            collector(env, maxManifestSizeBytes = 100).collectGarbage().status,
        )
        assertTrue(candidate.exists())
        assertEquals(10L * 1024 * 1024, CasGarbageCollector.DEFAULT_MAX_MANIFEST_SIZE_BYTES)

        for (key in listOf("", "..", "../must-survive", "C:/absolute", "\\\\server\\share", "//server/share", "bad\u0000key")) {
            writeManifest(env, "view", listOf(key))
            val result = collector(env).collectGarbage()
            assertEquals(CasGcStatus.ABORTED_MANIFEST, result.status, "key '$key' must abort")
            assertTrue(candidate.exists(), "fail-closed collection must not delete for key '$key'")
        }
    }

    @Test
    fun testSafetyGovernedParityFixturesAbortAndUnknownFieldIsAccepted() = runTest {
        val env = SourcesMcpEnvironment(tempDir)

        // Schema-invalid-but-parseable manifests are rejected by BOTH parsers (shared fixture).
        // Each malformed view is removed after its abort assertion so it cannot abort the later
        // unknown-field acceptance phase of this test.
        ManifestSafetyFixtures.sharedMalformedManifests.forEachIndexed { index, rawJson ->
            val view = env.viewsDir.resolve("malformed-parity-$index").also { it.createDirectories() }
            view.resolve("manifest.json").writeText(rawJson)
            val result = collector(env).collectGarbage()
            assertEquals(
                CasGcStatus.ABORTED_MANIFEST,
                result.status,
                "schema-invalid manifest '$rawJson' must abort the GC cycle",
            )
            assertEquals(0, result.deletedEntries, "fail-closed collection must delete nothing")
            view.deleteRecursively()
        }

        // A fully valid manifest with an extra unknown field demonstrates the documented divergence:
        // the lenient GC parser accepts/ignores it (design.md § JSON Strictness).
        val referenced = agedEntry(env, "unknown-field-referenced")
        val view = env.viewsDir.resolve("unknown-field-view").also { it.createDirectories() }
        view.resolve("manifest.json").writeText(
            ManifestSafetyFixtures.validManifestWithUnknownField(
                projectRoot = tempDir.toString(),
                casKeys = listOf(referenced.fileName.toString()),
            ),
        )
        val result = collector(env).collectGarbage()
        assertEquals(CasGcStatus.RAN, result.status, "the lenient GC parser must accept an unknown-field manifest")
        assertTrue(referenced.exists(), "entries referenced by the accepted manifest must be retained")
    }

    @Test
    fun testIntermediateDotDotVariantsOnlyRejectEscapingPaths() = runTest {
        val env = SourcesMcpEnvironment(tempDir)

        // Escaping variants must be rejected at the child-name level. Note that `a/b/../../c` is
        // NOT escaping (it normalizes to `c`) and is therefore covered by the accepted cases below.
        val escaping = listOf("a/../..", "../a", "a/../../b", "a/b/../../..", "a/../b/..", "sub/a/../../../b")
        for (key in escaping) {
            assertNull(
                CasGarbageCollector.referencedChildName(env.casDir, key),
                "escaping key '$key' must be rejected",
            )
        }

        // Inside-CAS normalization must be accepted (non-regression, per CasGarbageCollectorTest baseline).
        assertEquals("b", CasGarbageCollector.referencedChildName(env.casDir, "a/../b"))
        assertEquals("a", CasGarbageCollector.referencedChildName(env.casDir, "a/b/../c"))

        // Cycle-level check: an escaping intermediate `..` variant aborts fail-closed, an inside-CAS
        // variant is accepted and protects its top-level child.
        val survivor = agedEntry(env, "must-survive")
        writeManifest(env, "escaping-view", listOf("a/../../escape"))
        val aborted = collector(env).collectGarbage()
        assertEquals(CasGcStatus.ABORTED_MANIFEST, aborted.status, "escaping `..` variant must abort the cycle")
        assertTrue(survivor.exists(), "fail-closed collection must not delete")
        env.viewsDir.resolve("escaping-view").deleteRecursively()

        val normalizedInside = agedEntry(env, "inside-normalized")
        writeManifest(env, "inside-view", listOf("sub/../inside-normalized"))
        val ran = collector(env).collectGarbage()
        assertEquals(CasGcStatus.RAN, ran.status, "inside-CAS `..` normalization must not abort the cycle")
        assertTrue(normalizedInside.exists(), "inside-CAS normalization must protect the referenced child")
    }

    @Test
    fun testNestedManifestKeysProtectTheirTopLevelCasChild() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        val edge = agedEntry(env, "UNKNOWN-abc+def")
        val normalizedInside = agedEntry(env, "normalized-inside")
        writeManifest(env, "view", listOf("UNKNOWN-abc+def/ghi=", "sub/../normalized-inside"))

        val result = collector(env).collectGarbage()

        assertEquals(CasGcStatus.RAN, result.status)
        assertTrue(edge.exists())
        assertTrue(normalizedInside.exists())
        assertEquals("UNKNOWN-abc+def", CasGarbageCollector.referencedChildName(env.casDir, "UNKNOWN-abc+def/ghi="))
        assertEquals("normalized-inside", CasGarbageCollector.referencedChildName(env.casDir, "sub/../normalized-inside"))
    }

    @Test
    fun testTempClassificationAndSharedDeletionCap() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        val legacy = agedEntry(env, "_tmp_${uuid}_leftover")
        val unified = agedEntry(env, "norm-v1-key_tmp_${uuid}123")
        val regular = agedEntry(env, "regular")
        val referencedTmpText = agedEntry(env, "norm-v1-purl-pkg_npm_tmp_1_0_0")
        writeManifest(env, "view", listOf(referencedTmpText.fileName.toString()))

        val result = collector(env, maxDeletions = 2).collectGarbage()

        assertEquals(3, result.candidates)
        assertEquals(2, result.deletedEntries + result.deletedTempDirs)
        assertEquals(1, result.skippedEntries)
        assertTrue(referencedTmpText.exists())
        assertEquals(1, listOf(legacy, unified, regular).count { it.exists() })
    }

    @Test
    fun testBarrierAndEntryLockContentionSkipWithoutDeleting() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        val candidate = agedEntry(env, "busy-entry")
        val collector = collector(env)

        val barrier = FileLockManager.acquire(env.casGcBarrierLockFile)
        try {
            val blocked = collector.collectGarbage()
            assertEquals(CasGcStatus.SKIPPED_BARRIER, blocked.status)
            assertTrue(candidate.exists())
        } finally {
            barrier.release()
        }

        val entryLock = FileLockManager.acquire(env.locksDir.resolve("busy-entry.lock"))
        try {
            val result = collector.collectGarbage()
            assertEquals(CasGcStatus.RAN, result.status)
            assertEquals(1, result.candidates)
            assertEquals(1, result.skippedEntries)
            assertTrue(candidate.exists())
        } finally {
            entryLock.release()
        }
    }

    @Test
    fun testMissingDirectoriesAndDisabledCollectorAreNoOps() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        env.casDir.deleteRecursively()
        env.viewsDir.deleteRecursively()

        assertEquals(CasGcStatus.RAN, collector(env).collectGarbage().status)
        assertEquals(CasGcStatus.DISABLED, collector(env, enabled = false).collectGarbage().status)
        assertFalse(env.casDir.exists())
        assertFalse(env.viewsDir.exists())
    }

    @Test
    fun testEntryLockFailureIsContainedAndSweepContinues() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        val failing = agedEntry(env, "bad")
        val later = agedEntry(env, "good")
        env.locksDir.resolve("bad.lock").createDirectories()

        val result = collector(env).collectGarbage()

        assertEquals(CasGcStatus.RAN, result.status)
        assertEquals(1, result.failedDeletions)
        assertTrue(failing.exists())
        assertFalse(later.exists(), "a later candidate must still be processed")
    }

    @Test
    fun testToolsTreeIsRootedAndRetainsNewestTwoVersionsPerTool() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        val toolDir = env.casDir.resolve(CasGarbageCollector.TOOLS_DIR_NAME).resolve("python-inspector")
        // Four versions, N=2 retention must prune exactly the two oldest versions.
        for (version in listOf("0.15.2", "0.15.1", "0.14.0", "0.13.0")) {
            toolDir.resolve(version).resolve("os-arch").also { it.createDirectories() }
        }
        // An uncorrelated aged entry outside the tools tree still follows the normal reclamation rule.
        val unrelated = agedEntry(env, "unrelated-entry")

        val result = collector(env).collectGarbage()

        assertEquals(CasGcStatus.RAN, result.status)
        // The two newest versions are retained; the two oldest are pruned.
        assertTrue(toolDir.resolve("0.15.2").exists())
        assertTrue(toolDir.resolve("0.15.1").exists())
        assertFalse(toolDir.resolve("0.14.0").exists())
        assertFalse(toolDir.resolve("0.13.0").exists())
        // The cas/tools tree itself and the tool directory must survive (rooted, never deleted wholesale).
        assertTrue(env.casDir.resolve(CasGarbageCollector.TOOLS_DIR_NAME).exists())
        assertTrue(toolDir.exists())
        // The uncorrelated entry is reclaimed via the normal rule and counted separately.
        assertFalse(unrelated.exists())
        assertEquals(1, result.deletedEntries)
        assertEquals(2, result.deletedToolVersions)
    }

    @Test
    fun testToolsRetentionHonorsConfiguredVersionCountAndVersionOrdering() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        val toolDir = env.casDir.resolve(CasGarbageCollector.TOOLS_DIR_NAME).resolve("nuget-inspector")
        // Newest-first ordering includes a `v`-prefixed version to exercise the version comparator.
        for (version in listOf("v0.10.0", "v0.9.0", "0.8.0", "0.7.0")) {
            toolDir.resolve(version).resolve("win-x64").also { it.createDirectories() }
        }

        // Retain only 1 version to assert the retention count is configurable and honors ordering.
        val result = collector(env, retainedToolVersions = 1).collectGarbage()

        assertTrue(toolDir.resolve("v0.10.0").exists())
        assertFalse(toolDir.resolve("v0.9.0").exists())
        assertFalse(toolDir.resolve("0.8.0").exists())
        assertFalse(toolDir.resolve("0.7.0").exists())
        assertEquals(3, result.deletedToolVersions)
    }

    @Test
    fun testCompareVersionsOrdersNumericAndVPrefixedSegments() {
        assertTrue(CasGarbageCollector.compareVersions("v0.10.0", "v0.9.0") > 0)
        assertTrue(CasGarbageCollector.compareVersions("0.15.2", "0.15.1") > 0)
        assertTrue(CasGarbageCollector.compareVersions("0.16.0", "0.15.9") > 0)
        assertEquals(0, CasGarbageCollector.compareVersions("1.2.3", "v1.2.3"))
        assertTrue(CasGarbageCollector.compareVersions("0.9.0", "0.15.2") < 0)
    }

    @Test
    fun testNormalizationWorkDirectoriesUseNormalReclamationRule() = runTest {
        val env = SourcesMcpEnvironment(tempDir)
        val aged = agedEntry(env, ".normalization-backup-old")
        val fresh = env.casDir.resolve(".monorepo-isolation-fresh").also { it.createDirectories() }

        val result = collector(env).collectGarbage()

        assertFalse(aged.exists())
        assertTrue(fresh.exists())
        assertEquals(1, result.deletedEntries)
        assertEquals(0, result.deletedTempDirs)
    }

    @Test
    fun testParseHelpersApplyDocumentedDefaultsAndRanges() {
        assertTrue(CasGarbageCollector.parseEnabledFlag(" TrUe "))
        assertFalse(CasGarbageCollector.parseEnabledFlag("FALSE"))
        assertTrue(CasGarbageCollector.parseEnabledFlag("yes"))
        assertTrue(CasGarbageCollector.parseEnabledFlag(null))

        assertEquals(Duration.ofHours(1), CasGarbageCollector.parseMinAgeHours("1"))
        assertEquals(Duration.ofHours(8760), CasGarbageCollector.parseMinAgeHours("8760"))
        for (invalid in listOf(null, "abc", "-1", "0", "8761", "99999999999999999999999999")) {
            assertEquals(Duration.ofHours(24), CasGarbageCollector.parseMinAgeHours(invalid))
        }
    }

    @Test
    fun testReferencedChildNameRejectsUnsafePaths() {
        val env = SourcesMcpEnvironment(tempDir)
        for (key in listOf("", "..", "../outside", "C:/absolute", "\\\\server\\share", "//server/share", "bad\u0000key")) {
            assertNull(CasGarbageCollector.referencedChildName(env.casDir, key), "key '$key' must be rejected")
        }
        assertEquals("flat-key", CasGarbageCollector.referencedChildName(env.casDir, "flat-key"))
    }

    private fun collector(
        env: SourcesMcpEnvironment,
        enabled: Boolean = true,
        maxDeletions: Int = 200,
        retainedToolVersions: Int = 2,
        maxManifestSizeBytes: Long = CasGarbageCollector.DEFAULT_MAX_MANIFEST_SIZE_BYTES,
    ) = CasGarbageCollector(
        env = env,
        enabled = enabled,
        minEntryAge = Duration.ofHours(1),
        maxDeletionsPerCycle = maxDeletions,
        retainedToolVersions = retainedToolVersions,
        maxManifestSizeBytes = maxManifestSizeBytes,
        clock = clock,
    )

    private fun agedEntry(env: SourcesMcpEnvironment, name: String): Path =
        env.casDir.resolve(name).also {
            it.createDirectories()
            Files.setLastModifiedTime(it, FileTime.from(now.minus(Duration.ofHours(2))))
        }

    private fun writeManifest(env: SourcesMcpEnvironment, name: String, keys: List<String>): Path {
        val view = env.viewsDir.resolve(name).also { it.createDirectories() }
        val dependencies = keys.mapIndexed { index, key ->
            ViewDependency(
                id = "Maven:example:dependency-$index:1.0",
                casKey = key,
                ecosystem = "Maven",
                namespace = "example",
                name = "dependency-$index",
                version = "1.0",
            )
        }
        val manifest = ViewManifest(
            sessionId = name,
            timestamp = now.toString(),
            projectRoot = tempDir.toString(),
            scopes = emptySet(),
            depHash = "hash",
            dependencies = dependencies,
        )
        view.resolve("manifest.json").writeText(json.encodeToString(ViewManifest.serializer(), manifest))
        return view
    }
}
