package dev.rnett.sources.mcp

/**
 * Standardized "dev-scope" pattern table.
 *
 * Mirrors the OpenSpec change `self-contained-tool-provisioning` design section
 * "Dev-Scope Pattern Mapping" (and `specs/dependency-analysis/spec.md` "Dev-Scope Pattern
 * Mapping"): ecosystems with a stable named dev scope map to one or more scope-name patterns
 * (glob-style, `*` = any suffix), used for consistent dev-scope filtering. Pip has NO stable
 * named dev scope — Pip dev handling is via `python-inspector` markers/extras only, so it is
 * deliberately absent from the named-scope table.
 */
object DevScopePatterns {

    enum class Ecosystem(val label: String) {
        NPM("npm"),
        GRADLE("gradle"),
        MAVEN("maven"),
        PIP("pip"),
    }

    /**
     * Glob-style dev-scope patterns per ecosystem. An ecosystem with an empty pattern set
     * (Pip) declares no stable named dev scope.
     */
    val patterns: Map<Ecosystem, Set<String>> = mapOf(
        Ecosystem.NPM to setOf("devDependencies"),
        Ecosystem.GRADLE to setOf(
            "testImplementation*",
            "testRuntimeOnly*",
            "testCompile*",
            "developmentOnly",
            "testFixtures*",
        ),
        Ecosystem.MAVEN to setOf("test", "provided", "system"),
        // Pip has no stable named dev scope; dev handling is via extras/markers only.
        Ecosystem.PIP to emptySet(),
    )

    /** Returns true when [scopeName] is classified as a dev scope for [ecosystem]. */
    fun isDevScope(ecosystem: Ecosystem, scopeName: String): Boolean =
        patterns[ecosystem].orEmpty().any { globMatches(it, scopeName) }

    /** Whether [ecosystem] declares a stable named dev scope (Maven, Gradle, NPM; not Pip). */
    fun hasNamedDevScope(ecosystem: Ecosystem): Boolean =
        patterns[ecosystem].orEmpty().isNotEmpty()

    private fun globMatches(pattern: String, value: String): Boolean {
        val regex = buildString {
            append('^')
            for (ch in pattern) {
                if (ch == '*') append(".*") else append(Regex.escape(ch.toString()))
            }
            append('$')
        }
        return Regex(regex).matches(value)
    }
}
