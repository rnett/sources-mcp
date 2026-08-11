package dev.rnett.sources.mcp

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.DependencyGraph
import org.ossreviewtoolkit.model.DependencyGraphNode
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.RootDependencyIndex
import org.ossreviewtoolkit.model.VcsInfo
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScopeFilterServiceTest {

    @TempDir
    lateinit var tempDir: Path

    private val service = ScopeFilterService()

    private fun makePkg(id: Identifier) = Package(
        id = id,
        declaredLicenses = emptySet(),
        description = "Test package",
        homepageUrl = "https://example.com",
        binaryArtifact = RemoteArtifact.EMPTY,
        sourceArtifact = RemoteArtifact.EMPTY,
        vcs = VcsInfo.EMPTY,
    )

    /** Builds an [AnalyzerResult] where each package is recorded under exactly the given scopes. */
    private fun makeAnalyzerResult(vararg pkgScopePairs: Pair<Package, Set<String>>): AnalyzerResult {
        val pkgs = pkgScopePairs.map { it.first }
        val pkgIds = pkgs.map { it.id }
        val nodes = pkgIds.mapIndexed { i, _ -> DependencyGraphNode(pkg = i, fragment = 0) }
        val dummyProjectId = Identifier("Maven", "com", "root", "1.0")
        val scopeMap = mutableMapOf<String, MutableList<RootDependencyIndex>>()
        pkgScopePairs.forEachIndexed { i, (_, scopes) ->
            scopes.forEach { scope ->
                val qualified = DependencyGraph.qualifyScope(dummyProjectId, scope)
                scopeMap.getOrPut(qualified) { mutableListOf() } += RootDependencyIndex(root = i, fragment = 0)
            }
        }
        val graph = DependencyGraph(packages = pkgIds, scopes = scopeMap, nodes = nodes, edges = emptySet())
        return AnalyzerResult(
            projects = emptySet(),
            packages = pkgs.toSet(),
            dependencyGraphs = mapOf("Maven" to graph),
        )
    }

    private fun makeResult(vararg scopePairs: Pair<String, Set<String>>): AnalyzerResult {
        val pkgs = scopePairs.map { (name, _) -> makePkg(Identifier("Maven", "com.example", name, "1.0.0")) }
        val pairs = pkgs.mapIndexed { i, pkg -> pkg to scopePairs[i].second }
        return makeAnalyzerResult(*pairs.toTypedArray())
    }

    @Test
    fun testSuffixScopeMatchingIsAnchoredAndCaseSensitive() {
        // Invariant #32: `depScope == userScope || depScope.endsWith(":$userScope")`, `:`-anchored.
        val result = makeResult(
            "in-prod" to setOf("app:implementation"),
            "not-a-match" to setOf("implementationx"),
            "upper-case" to setOf("APP:Implementation"),
            "exact-only" to setOf("implementation"),
        )

        val filtered = service.filterPackagesByScopes(result, setOf("implementation"))
        val names = filtered.map { it.id.name }.toSet()

        assertTrue("in-prod" in names, "`app:implementation` must match requested `implementation`")
        assertTrue("exact-only" in names, "exact `implementation` must match")
        assertFalse("not-a-match" in names, "`implementationx` must NOT match (not `:`-anchored)")
        assertFalse("upper-case" in names, "Scope matching must be case-sensitive")
    }

    @Test
    fun testMatchesScopeRuleIsExactSetIdentity() {
        // Exact, case-sensitive set equality when requested is non-empty.
        assertTrue(service.matchesScopeRule(setOf("a", "b"), setOf("a", "b")))
        assertTrue(service.matchesScopeRule(setOf("a", "b"), setOf("b", "a")), "Order must not matter")
        assertFalse(service.matchesScopeRule(setOf("a", "b"), setOf("a")), "Subset must not match")
        assertFalse(service.matchesScopeRule(setOf("a", "b"), setOf("A", "b")), "Must be case-sensitive")
        assertFalse(service.matchesScopeRule(setOf("a", "b"), setOf("a", "b", "c")), "Superset must not match")
    }

    @Test
    fun testEmptyRequestedScopeSetMatchesEverything() {
        // Empty requested set => every variant matches, including empty manifest scopes.
        assertTrue(service.matchesScopeRule(setOf("a", "b"), emptySet()))
        assertTrue(service.matchesScopeRule(emptySet(), emptySet()))

        val result = makeResult(
            "lib-a" to setOf("compile"),
            "lib-b" to setOf("test"),
            "lib-c" to setOf("app:implementation"),
        )
        val filtered = service.filterPackagesByScopes(result, emptySet())
        assertEquals(3, filtered.size, "Empty requested scope set means no filtering")
    }

    @Test
    fun testValidateDependencyIdentifiersAcceptsValidAndRejectsUnsafe() {
        val sourcesDir = tempDir.resolve("sources").also { it.createDirectories() }
        val valid = makePkg(Identifier("Maven", "com.example", "good-lib", "1.0.0"))
        service.validateDependencyIdentifiers(listOf(valid), sourcesDir)

        // Go-style name with single '/' (e.g. github.com/pkg/errors) must be accepted.
        val goStyle = makePkg(Identifier("Go", "", "github.com/pkg/errors", "0.9.1"))
        service.validateDependencyIdentifiers(listOf(goStyle), sourcesDir)

        // Double slash must be rejected (path separator abuse).
        val doubleSlash = makePkg(Identifier("Maven", "com.example", "bad//name", "1.0.0"))
        assertFailsWith<IllegalArgumentException> {
            service.validateDependencyIdentifiers(listOf(doubleSlash), sourcesDir)
        }

        // Characters outside the allowlist must be rejected.
        val unsafeName = makePkg(Identifier("Maven", "com.example", "bad!name", "1.0.0"))
        assertFailsWith<IllegalArgumentException> {
            service.validateDependencyIdentifiers(listOf(unsafeName), sourcesDir)
        }

        // Backslash separator must be rejected.
        val backslashVersion = makePkg(Identifier("Maven", "com.example", "lib", "1.0\\0"))
        assertFailsWith<IllegalArgumentException> {
            service.validateDependencyIdentifiers(listOf(backslashVersion), sourcesDir)
        }
    }
}
