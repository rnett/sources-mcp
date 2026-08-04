package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.normalization.PipelineNormalizationService
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Hash
import org.ossreviewtoolkit.model.HashAlgorithm
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.VcsInfo
import org.ossreviewtoolkit.model.VcsType
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DependencySourcesDownloaderKeyTest {
    @TempDir
    lateinit var tempDir: Path

    private val downloader by lazy {
        DependencySourcesDownloader(
            env = SourcesMcpEnvironment(tempDir),
            normalizationPipeline = mockk<PipelineNormalizationService>(),
        )
    }

    @Test
    fun testTempDirectoryNamesUseOnlyAnchoredUuidForms() {
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        assertTrue(DependencySourcesDownloader.isTempDirName("_tmp_${uuid}_suffix"))
        assertTrue(DependencySourcesDownloader.isTempDirName("norm-v1-key_tmp_${uuid}123"))
        assertFalse(DependencySourcesDownloader.isTempDirName("normal_tmp_key"))
        assertFalse(DependencySourcesDownloader.isTempDirName("key_tmp_not-a-uuid"))
        assertFalse(DependencySourcesDownloader.isTempDirName("prefix-key_tmp_${uuid}-bad"))
    }

    @Test
    fun testHashAndVcsKeysSanitizeEveryForeignComponent() {
        val hashValues = listOf("../../etc", "a+b/c=", "..", "", "-tmp-", "x123e4567-e89b-12d3-a456-426614174000")
        for (value in hashValues) {
            val pkg = packageWithHash(Hash(value, HashAlgorithm.UNKNOWN))
            assertKeyShape(downloader.getCasKey(pkg))
        }
        val sha256 = packageWithHash(Hash("a".repeat(64), HashAlgorithm.SHA256))
        assertEquals("SHA_256-${"a".repeat(64)}", downloader.getCasKey(sha256))

        val vcsPackage = basePackage(
            vcs = VcsInfo(
                type = VcsType("git/evil"),
                url = "https://example.com/repo.git",
                revision = "../../revision+value",
                path = "sub/path",
            )
        )
        assertKeyShape(downloader.getCasKey(vcsPackage))
    }

    @Test
    fun testProducedKeysAreDisjointFromTempNamesAndAcceptedByCollector() {
        val env = SourcesMcpEnvironment(tempDir)
        val packages = listOf(
            packageWithHash(Hash("a+b/c=", HashAlgorithm.UNKNOWN)),
            packageWithHash(Hash("a".repeat(64), HashAlgorithm.SHA256)),
            basePackage(Identifier("NPM", "", "tmp", "1.0.0")),
            basePackage(
                vcs = VcsInfo(
                    type = VcsType.GIT,
                    url = "https://example.com/a/b.git",
                    revision = "feature/tmp/123e4567-e89b-12d3-a456-426614174000",
                    path = "../src",
                )
            ),
        )

        for (pkg in packages) {
            val raw = downloader.getCasKey(pkg)
            val normalized = downloader.getNormalizedCasKey(raw)
            assertKeyShape(raw)
            assertKeyShape(normalized)
            assertFalse(DependencySourcesDownloader.isTempDirName(normalized))
            assertEquals(normalized, CasGarbageCollector.referencedChildName(env.casDir, normalized))
        }
    }

    private fun packageWithHash(hash: Hash): Package = basePackage(
        sourceArtifact = RemoteArtifact("https://example.com/source", hash)
    )

    private fun basePackage(
        id: Identifier = Identifier("Maven", "example", "artifact", "1.0"),
        sourceArtifact: RemoteArtifact = RemoteArtifact.EMPTY,
        vcs: VcsInfo = VcsInfo.EMPTY,
    ) = Package(
        id = id,
        declaredLicenses = emptySet(),
        description = "test",
        homepageUrl = "https://example.com",
        binaryArtifact = RemoteArtifact.EMPTY,
        sourceArtifact = sourceArtifact,
        vcs = vcs,
    )

    private fun assertKeyShape(key: String) {
        assertTrue(Regex("^[A-Za-z0-9_-]+$").matches(key), "key must be one safe path segment: $key")
        assertFalse('/' in key)
        assertFalse('\\' in key)
        assertFalse('.' in key)
        assertTrue(key != "." && key != "..")
    }
}
