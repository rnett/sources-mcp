package dev.rnett.sources.mcp

/**
 * Registry of known KMP platform suffixes and helper methods for detecting and matching them.
 *
 * This is the **gate** for KMP cross-artifact deduplication: before any filesystem work, we scan
 * the in-memory package list for names ending with one of these suffixes. If none match, we skip
 * all dedup work.
 *
 * Suffixes are lowercase. When multiple suffixes could match a single name (e.g. `-js` vs `-wasm-js`),
 * the longest matching suffix wins.
 */
object KmpPlatformSuffixes {

    /** All known KMP platform suffixes, stored lowercase for case-insensitive matching. */
    private val KNOWN_SUFFIXES: Set<String> = setOf(
        // Scripted targets
        "-jvm",
        "-js",
        "-wasm-js",
        "-wasm-wasi",

        // Android native variants
        "-android",
        "-androidnative-arm32",
        "-androidnative-arm64",
        "-androidnative-x64",
        "-androidnative-x86",

        // Apple platforms
        "-ios-arm64",
        "-ios-simulatorarm64",
        "-ios-x64",
        "-macos-arm64",
        "-macos-x64",
        "-tvos-arm64",
        "-tvos-simulatorarm64",
        "-tvos-x64",
        "-watchos-arm64",
        "-watchos-simulatorarm64",
        "-watchos-x64",
        "-watchos-x86",

        // Linux variants
        "-linux",
        "-linux-x64",
        "-linux-arm64",
        "-linux-arm32hfp",

        // Windows (MinGW) variants
        "-mingw-x64",
        "-mingw-x86",
    )

    /**
     * Returns `true` if any package name in the given list ends with a known KMP platform suffix.
     *
     * This is a pure string operation — zero filesystem I/O. It is used as the entry condition
     * for the entire dedup path.
     */
    fun hasAnyPlatformSuffix(names: Collection<String>): Boolean =
        names.any { name -> endsWithKnownPlatformSuffix(name) }

    /**
     * Checks whether [path] ends with any known KMP platform suffix, using longest-match precedence.
     *
     * For example `"library-wasm-js"` matches both `-js` and `-wasm-js`; this method selects
     * the longest suffix (`-wasm-js`).
     *
     * @return `true` if the path ends with at least one known suffix.
     */
    fun endsWithKnownPlatformSuffix(path: String): Boolean {
        val lower = path.lowercase()
        return KNOWN_SUFFIXES.any { suffix -> lower.endsWith(suffix) }
    }

    /**
     * Resolves the best (longest) matching suffix for [path], or `null` if none matches.
     *
     * Returns the full suffix including its leading hyphen (e.g. `"-wasm-js"`).
     */
    private fun resolveLongestSuffix(path: String): String? {
        val lower = path.lowercase()
        var best: String? = null
        var bestLen = -1
        for (suffix in KNOWN_SUFFIXES) {
            if (lower.endsWith(suffix)) {
                val len = suffix.length
                if (len > bestLen) {
                    best = suffix
                    bestLen = len
                }
            }
        }
        return best
    }

    /**
     * Strips the longest matching KMP platform suffix from [name] and returns the base name.
     *
     * If no suffix matches, returns `null`.
     *
     * @return the name with the trailing suffix removed, or `null` if no suffix matched.
     */
    fun stripPlatformSuffix(name: String): String? {
        val suffix = resolveLongestSuffix(name) ?: return null
        // Remove the trailing suffix by taking the substring before it.
        return name.substring(0, name.length - suffix.length)
    }

    /**
     * Derives the platform label from a package name that ends with a known suffix.
     * The label is the suffix without its leading hyphen (e.g. `"-jvm"` → `"jvm"`, `"-wasm-js"` → `"wasm-js"`).
     *
     * Uses longest-match precedence for disambiguation.
     *
     * @return the platform label, or `null` if no known suffix matched.
     */
    fun extractPlatformLabel(name: String): String? {
        val suffix = resolveLongestSuffix(name) ?: return null
        // Strip the leading hyphen to get the label
        return suffix.substring(1)
    }
}
