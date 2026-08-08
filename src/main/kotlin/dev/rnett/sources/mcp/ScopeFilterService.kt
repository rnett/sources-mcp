package dev.rnett.sources.mcp

import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.Scope
import java.nio.file.Path

/**
 * Owns the scope-filtering semantics used by `sync()` (dependency-level inclusion) and by the
 * staleness check (view selection), plus the pre-flight dependency-identifier validation contract.
 *
 * Dependency-level inclusion uses the documented suffix predicate (Invariant #32):
 * `depScope == userScope || depScope.endsWith(":$userScope")` — case-sensitive, anchored at a `:`
 * boundary, OR-combined across requested scopes, and NOT exact equality. A recorded `app:implementation`
 * matches requested `implementation`; a recorded `implementationx` does not. An empty requested set
 * means no filtering (every dependency is included).
 *
 * View selection ([matchesScopeRule]) is exact, case-sensitive, order-independent set equality when a
 * non-empty scope set is requested, and matches every variant when the requested set is empty.
 */
class ScopeFilterService {

    /**
     * Returns the packages whose recorded dependency scopes include at least one requested scope
     * (or all packages when [scopes] is empty).
     */
    fun filterPackagesByScopes(
        result: AnalyzerResult,
        scopes: Set<String>,
    ): List<Package> {
        val allDepsWithScopes = extractDependenciesWithScopes(result)
        return if (scopes.isEmpty()) {
            allDepsWithScopes.map { it.first }
        } else {
            allDepsWithScopes.filter { (_, depScopes) ->
                depScopes.any { depScope ->
                    scopes.any { userScope ->
                        depScope == userScope || depScope.endsWith(":$userScope")
                    }
                }
            }.map { it.first }
        }
    }

    /**
     * Pre-flight validation of dependency identifiers before any filesystem operation: rejects path
     * separators, rejects characters outside the allowlist, and verifies the resolved identifier path
     * stays within [sourcesDir] (escape check). Message strings are part of the contract.
     */
    fun validateDependencyIdentifiers(packages: List<Package>, sourcesDir: Path) {
        val allowlist = Regex("^[a-zA-Z0-9._\\[\\]-]*$")

        for (pkg in packages) {
            val components = listOf(
                "ecosystem" to pkg.id.type,
                "namespace" to pkg.id.namespace,
                "name" to pkg.id.name,
                "version" to pkg.id.version,
            )
            for ((fieldName, value) in components) {
                require(!value.contains("/") && !value.contains("\\")) {
                    "Dependency $fieldName contains path separator: '$value'"
                }
                require(allowlist.matches(value)) {
                    "Dependency $fieldName contains unsafe characters: '$value'"
                }
            }

            val testPath = sourcesDir.resolve("${pkg.id.type}/${pkg.id.namespace}/${pkg.id.name}/${pkg.id.version}").normalize()
            require(testPath.startsWith(sourcesDir)) {
                "Dependency path escapes sources directory"
            }
        }
    }

    /**
     * Exact set-identity view-selection rule: when [requested] is empty every variant matches; when
     * non-empty, equality with the stored [manifestScopes] is required.
     */
    fun matchesScopeRule(manifestScopes: Set<String>, requested: Set<String>): Boolean =
        requested.isEmpty() || manifestScopes == requested

    fun extractDependenciesWithScopes(result: AnalyzerResult): List<Pair<Package, Set<String>>> {
        val depToScopes = mutableMapOf<Identifier, MutableSet<String>>()
        val packagesById = result.packages.associateBy { it.id }

        collectScopeDeps(result.dependencyGraphs.values.flatMap { it.createScopes() }, depToScopes)
        collectScopeDeps(result.projects.flatMap { it.scopes }, depToScopes)

        return depToScopes.mapNotNull { (id, scopes) ->
            packagesById[id]?.let { it to scopes }
        }
    }

    private fun collectScopeDeps(
        scopes: Collection<Scope>,
        depToScopes: MutableMap<Identifier, MutableSet<String>>
    ) {
        for (scope in scopes) {
            for (depId in scope.collectDependencies()) {
                depToScopes.getOrPut(depId) { mutableSetOf() } += scope.name
            }
        }
    }
}
