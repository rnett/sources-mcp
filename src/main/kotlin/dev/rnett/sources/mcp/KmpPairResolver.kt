package dev.rnett.sources.mcp

/**
 * Represents a matched common/platform pair for KMP cross-artifact deduplication.
 *
 * @param common The common (base) package whose name does NOT end with a platform suffix.
 * @param platform The platform-specific package whose name ends with a known suffix.
 * @param platformLabel The derived platform label (suffix without leading hyphen), e.g. `"jvm"`, `"wasm-js"`.
 */
data class PlatformPair(
    val common: ViewDependency,
    val platform: ViewDependency,
    val platformLabel: String,
) {
    override fun toString(): String = "PlatformPair(common=$common, platform=$platform, label=$platformLabel)"
}

/**
 * Resolves KMP common/platform pairs from a list of resolved packages by matching on group,
 * base name, and known platform suffixes.
 *
 * A **platform package** is one whose name ends with a known KMP platform suffix.
 * A **common package** is the corresponding package with that suffix stripped, in the same group.
 * Each platform package can form at most one pair with its common counterpart.
 * A single common package may pair with multiple platform packages.
 *
 * Suffix matching uses **longest-match precedence**: if both `-js` and `-wasm-js` match,
 * the longer suffix (`-wasm-js`) is selected, deriving base `library` with label `wasm-js`
 * rather than base `library-wasm` with label `js`.
 *
 * Packages with no matching common partner are left unpaired and remain eligible for normal linking.
 */
class KmpPairResolver(
    private val suffixes: KmpPlatformSuffixes = KmpPlatformSuffixes,
) {

    /**
     * Resolves KMP common/platform pairs from the given list of resolved packages.
     *
     * Indexes packages by `(group, name)` for O(1) lookup, then for each platform package
     * derives the expected common name and emits a pair if found.
     *
     * @param packages The full list of resolved packages (from view assembly).
     * @return A list of [PlatformPair]s; empty if no KMP pairs were detected.
     */
    fun resolve(packages: List<ViewDependency>): List<PlatformPair> {
        if (packages.isEmpty()) return emptyList()

        // Step 0: Quick gate — scan all names for any known platform suffix.
        val packageNames = packages.map { it.name }
        if (!suffixes.hasAnyPlatformSuffix(packageNames)) {
            return emptyList()
        }

        // Step 1: Index packages by (namespace, name) for O(1) lookup.
        val indexByGroupAndName: Map<String, Map<String, ViewDependency>> = packages
            .groupBy { it.namespace }
            .mapValues { entry ->
                entry.value.associateBy { dep -> dep.name }
            }

        // Step 2: For each platform package, find its common counterpart.
        val pairs = mutableListOf<PlatformPair>()

        for (pkg in packages) {
            val platformLabel = suffixes.extractPlatformLabel(pkg.name) ?: continue
            val baseName = suffixes.stripPlatformSuffix(pkg.name) ?: continue

            // Look up the common package using the same namespace and the base name.
            val commonPkg = indexByGroupAndName[pkg.namespace]?.get(baseName)
            if (commonPkg != null) {
                pairs.add(PlatformPair(commonPkg, pkg, platformLabel))
            }
            // If commonPkg is absent, this platform package is standalone — skip silently.
        }

        return pairs
    }
}
