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
 * Synthetic build scopes (`build:gradlePlugins`, `build:mavenExtensions`) are an intentional
 * documented deviation per Invariant #32: they use exact case-sensitive full-name matching only
 * (no suffix rewrite) and are exempt from user suffix filtering. They are yielded whenever a sync
 * is build-aware (unconditional Gradle discovery when ORT detects Gradle-managed files).
 *
 * View selection ([matchesScopeRule]) is exact, case-sensitive, order-independent set equality when a
 * non-empty scope set is requested, and matches every variant when the requested set is empty.
 */
class ScopeFilterService {

    companion object {
        const val GRADLE_PLUGINS_SCOPE = "build:gradlePlugins"
        const val MAVEN_EXTENSIONS_SCOPE = "build:mavenExtensions"
        val SYNTHETIC_SCOPES = setOf(GRADLE_PLUGINS_SCOPE, MAVEN_EXTENSIONS_SCOPE)
        private const val SYNTHETIC_PREFIX = "build:"

        /** Upstream ORT alias for synthetic build scopes (Phase 2). Internal `build:` remains canonical. */
        const val UPSTREAM_BUILDSCRIPT_PREFIX = "buildscript:"
    }

    /**
     * Returns the packages whose recorded dependency scopes include at least one requested scope
     * (or all packages when [scopes] is empty). Synthetic `build:` scopes use exact case-sensitive
     * matching only; user scopes use suffix predicate.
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
                        matchesScopeFilter(depScope, userScope)
                    }
                }
            }.map { it.first }
        }
    }

    internal fun matchesScopeFilter(depScope: String, userScope: String): Boolean {
        // Synthetic build scopes: exact case-sensitive full-name matching only (Invariant #32).
        if (depScope.startsWith(SYNTHETIC_PREFIX)) {
            return depScope == userScope
        }
        // User scopes: suffix predicate.
        return depScope == userScope || depScope.endsWith(":$userScope")
    }

    /**
     * Pre-flight validation of dependency identifiers before any filesystem operation: rejects path
     * separators, rejects characters outside the allowlist, and verifies the resolved identifier path
     * stays within [sourcesDir] (escape check). Message strings are part of the contract.
     */
    fun validateDependencyIdentifiers(packages: List<Package>, sourcesDir: Path) {
        // Go (and other ecosystems) legitimately use '/' in the package name (e.g. github.com/pkg/errors).
        // Allow '/' in namespace/name while still rejecting backslash separators, illegal characters,
        // and path-escape attempts. The per-component allowlist is expanded to include '/' and '@'
        // (npm scopes) and ':' (version ranges) so real ORT identifiers pass validation.
        val allowlist = Regex("^[a-zA-Z0-9._\\[\\]/@:-]*$")

        for (pkg in packages) {
            val components = listOf(
                "ecosystem" to pkg.id.type,
                "namespace" to pkg.id.namespace,
                "name" to pkg.id.name,
                "version" to pkg.id.version,
            )
            for ((fieldName, value) in components) {
                require(!value.contains("\\")) {
                    "Dependency $fieldName contains path separator: '$value'"
                }
                // Reject empty path segments like '//' that could be abused; allow single '/' in Go names.
                require(!value.contains("//")) {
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
