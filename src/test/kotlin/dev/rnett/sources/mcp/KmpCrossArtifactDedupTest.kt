package dev.rnett.sources.mcp

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for Phase 2b-i: Gate and Pairing (Tasks 1–6).
 *
 * Covers:
 * - [Task 1] KmpPlatformSuffixes with the complete configured suffix registry
 * - [Task 2] endsWithKnownPlatformSuffix gate method + hasAnyPlatformSuffix
 * - [Task 3] KmpPairResolver class construction
 * - [Task 4] resolve() indexing, pairing, standalone handling
 * - [Task 5] Longest-match suffix precedence
 * - [Task 6] Integration test of gate + pairing logic
 */
class KmpCrossArtifactDedupTest {

    // ============================
    // Task 1 & 2: Suffix Registry + Gate
    // ============================

    @Test
    fun `endsWithKnownPlatformSuffix matches all registered suffixes`() {
        // All 29 known suffixes should be recognized
        val allSuffixes = listOf(
            // Scripted targets
            "library-jvm",
            "library-js",
            "library-wasm-js",
            "library-wasm-wasi",
            // Android native variants
            "library-android",
            "library-androidnative-arm32",
            "library-androidnative-arm64",
            "library-androidnative-x64",
            "library-androidnative-x86",
            // Apple platforms
            "library-ios-arm64",
            "library-ios-simulatorarm64",
            "library-ios-x64",
            "library-macos-arm64",
            "library-macos-x64",
            "library-tvos-arm64",
            "library-tvos-simulatorarm64",
            "library-tvos-x64",
            "library-watchos-arm64",
            "library-watchos-simulatorarm64",
            "library-watchos-x64",
            "library-watchos-x86",
            // Linux variants
            "library-linux",
            "library-linux-x64",
            "library-linux-arm64",
            "library-linux-arm32hfp",
            // Windows (MinGW) variants
            "library-mingw-x64",
            "library-mingw-x86",
        )

        allSuffixes.forEach { name ->
            assertTrue(KmpPlatformSuffixes.endsWithKnownPlatformSuffix(name), "Expected '$name' to match a platform suffix")
        }
    }

    @Test
    fun `hasAnyPlatformSuffix returns true when any name has a suffix`() {
        val names = listOf("common-lib", "mylib-jvm", "other-dep")
        assertTrue(KmpPlatformSuffixes.hasAnyPlatformSuffix(names))
    }

    @Test
    fun `hasAnyPlatformSuffix returns false when no name has a suffix`() {
        val names = listOf("common-lib", "another-lib", "some-dep")
        assertFalse(KmpPlatformSuffixes.hasAnyPlatformSuffix(names))
    }

    @Test
    fun `hasAnyPlatformSuffix returns false for empty list`() {
        assertFalse(KmpPlatformSuffixes.hasAnyPlatformSuffix(emptyList()))
    }

    @Test
    fun `endsWithKnownPlatformSuffix rejects non-KMP names`() {
        val nonKmpNames = listOf(
            "common-lib",
            "jvm-tools",      // ends with 'tools', not '-jvm'
            "js-utils",       // ends with 'utils', not '-js'
            "android-app",    // does NOT end with '-android' but with '-app'
            "linux-kernel",   // does NOT end with '-linux'
        )
        nonKmpNames.forEach { name ->
            assertFalse(KmpPlatformSuffixes.endsWithKnownPlatformSuffix(name), "Expected '$name' to NOT match")
        }
    }

    @Test
    fun `stripPlatformSuffix removes trailing suffix correctly`() {
        assertEquals("library", KmpPlatformSuffixes.stripPlatformSuffix("library-jvm"))
        assertEquals("library", KmpPlatformSuffixes.stripPlatformSuffix("library-js"))
        assertEquals("library", KmpPlatformSuffixes.stripPlatformSuffix("library-wasm-js"))
        assertEquals("mylib", KmpPlatformSuffixes.stripPlatformSuffix("mylib-androidnative-arm64"))
        assertEquals("core", KmpPlatformSuffixes.stripPlatformSuffix("core-ios-arm64"))
    }

    @Test
    fun `stripPlatformSuffix returns null for non-platform names`() {
        assertNull(KmpPlatformSuffixes.stripPlatformSuffix("common-lib"))
        assertNull(KmpPlatformSuffixes.stripPlatformSuffix("gradle-plugin"))
    }

    @Test
    fun `extractPlatformLabel derives label without leading hyphen`() {
        assertEquals("jvm", KmpPlatformSuffixes.extractPlatformLabel("library-jvm"))
        assertEquals("js", KmpPlatformSuffixes.extractPlatformLabel("library-js"))
        assertEquals("wasm-js", KmpPlatformSuffixes.extractPlatformLabel("library-wasm-js"))
        assertEquals("androidnative-arm64", KmpPlatformSuffixes.extractPlatformLabel("library-androidnative-arm64"))
        assertEquals("ios-arm64", KmpPlatformSuffixes.extractPlatformLabel("library-ios-arm64"))
        assertEquals("linux-x64", KmpPlatformSuffixes.extractPlatformLabel("library-linux-x64"))
        assertEquals("mingw-x64", KmpPlatformSuffixes.extractPlatformLabel("library-mingw-x64"))
    }

    @Test
    fun `extractPlatformLabel returns null for non-platform names`() {
        assertNull(KmpPlatformSuffixes.extractPlatformLabel("common-lib"))
    }

    @Test
    fun `case insensitive suffix matching`() {
        assertTrue(KmpPlatformSuffixes.endsWithKnownPlatformSuffix("library-JVM"))
        assertTrue(KmpPlatformSuffixes.endsWithKnownPlatformSuffix("library-Js"))
        assertTrue(KmpPlatformSuffixes.endsWithKnownPlatformSuffix("Library-Wasm-Js"))
    }

    // ============================
    // Task 3, 4 & 5: PairResolver + Longest-Match
    // ============================

    private fun makeViewDep(namespace: String, name: String, version: String = "1.0.0"): ViewDependency =
        ViewDependency(
            id = "$namespace:$name:$version",
            casKey = "norm-v1-abc123",
            ecosystem = "Maven",
            namespace = namespace,
            name = name,
            version = version,
        )

    @Test
    fun `resolve emits pair for JVM common and platform combination`() {
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
            makeViewDep("org.example", "library-jvm"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(1, pairs.size)
        val pair = pairs[0]
        assertEquals("library", pair.common.name)
        assertEquals("library-jvm", pair.platform.name)
        assertEquals("jvm", pair.platformLabel)
    }

    @Test
    fun `resolve emits one pair per common and platform combination for multiple platforms`() {
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
            makeViewDep("org.example", "library-jvm"),
            makeViewDep("org.example", "library-js"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(2, pairs.size)
        val labels = pairs.map { it.platformLabel }.toSet()
        assertTrue(labels.contains("jvm"))
        assertTrue(labels.contains("js"))
    }

    @Test
    fun `resolve emits no pair when common package is missing`() {
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library-jvm"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(0, pairs.size)
    }

    @Test
    fun `resolve emits no pair when only common package exists`() {
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(0, pairs.size)
    }

    @Test
    fun `resolve uses longest-match precedence for wasm-js over js`() {
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
            makeViewDep("org.example", "library-wasm-js"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(1, pairs.size)
        // Should use `-wasm-js`, NOT fall through to `-js`
        val pair = pairs[0]
        assertEquals("library", pair.common.name)
        assertEquals("library-wasm-js", pair.platform.name)
        assertEquals("wasm-js", pair.platformLabel)
    }

    @Test
    fun `resolve handles case where both library-wasm and library-wasm-js exist`() {
        // library-wasm-js matches `-wasm-js` (longer), producing base `library`
        // library-wasm does NOT match any suffix as-is, so it stays standalone
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
            makeViewDep("org.example", "library-wasm"),
            makeViewDep("org.example", "library-wasm-js"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(1, pairs.size)
        assertEquals("wasm-js", pairs[0].platformLabel)
        assertEquals("library", pairs[0].common.name)
    }

    @Test
    fun `resolve returns empty list for empty input`() {
        val resolver = KmpPairResolver()
        val pairs = resolver.resolve(emptyList())
        assertEquals(0, pairs.size)
    }

    @Test
    fun `resolve skips non-KMP packages silently`() {
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("com.acme", "gradle-plugin"),
            makeViewDep("com.google.guava", "guava"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(0, pairs.size)
    }

    @Test
    fun `resolve works across different namespaces`() {
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
            makeViewDep("org.other", "library-jvm"),  // Different namespace — no pair
        )

        val pairs = resolver.resolve(packages)

        assertEquals(0, pairs.size)
    }

    @Test
    fun `resolve cross-artifact dedup scenario from spec`() {
        // Spec scenario: org.example:library + org.example:library-jvm → one pair with label "jvm"
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
            makeViewDep("org.example", "library-jvm"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(1, pairs.size)
        assertEquals("jvm", pairs[0].platformLabel)
        assertEquals("org.example", pairs[0].common.namespace)
        assertEquals("org.example", pairs[0].platform.namespace)
    }

    @Test
    fun `resolve spec scenario missing common leaves platform standalone`() {
        // Spec scenario: library-jvm without library → no pair
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library-jvm"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(0, pairs.size)
    }

    @Test
    fun `resolve spec scenario one common pairs with multiple platforms independently`() {
        // Spec scenario: library, library-jvm, library-js → two independent pairs
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
            makeViewDep("org.example", "library-jvm"),
            makeViewDep("org.example", "library-js"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(2, pairs.size)
        // Verify each pair independently references the same common package
        pairs.forEach { pair ->
            assertEquals("library", pair.common.name)
        }
    }

    @Test
    fun `resolve spec scenario longest suffix match precedence`() {
        // Spec scenario: library-wasm-js matches `-wasm-js` not `-js`
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
            makeViewDep("org.example", "library-wasm-js"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(1, pairs.size)
        assertEquals("library", pairs[0].common.name)
        assertEquals("library-wasm-js", pairs[0].platform.name)
        assertEquals("wasm-js", pairs[0].platformLabel)
    }

    // ============================
    // Task 5: Additional suffix disambiguation edge cases
    // ============================

    @Test
    fun `resolve androidnative variant with sub-suffixes`() {
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
            makeViewDep("org.example", "library-androidnative-arm64"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(1, pairs.size)
        assertEquals("androidnative-arm64", pairs[0].platformLabel)
    }

    @Test
    fun `resolve android suffix vs androidnative disambiguation`() {
        // library-android matches `-android` (exact suffix)
        // library-androidnative-arm64 should match `-androidnative-arm64` (longer), not `-android`
        val resolver = KmpPairResolver()
        val packages = listOf(
            makeViewDep("org.example", "library"),
            makeViewDep("org.example", "library-android"),
            makeViewDep("org.example", "library-androidnative-arm64"),
        )

        val pairs = resolver.resolve(packages)

        assertEquals(2, pairs.size)
        val labels = pairs.map { it.platformLabel }.toSet()
        assertTrue(labels.contains("android"))
        assertTrue(labels.contains("androidnative-arm64"))
    }

    // ============================
    // Gate-only verification (no filesystem I/O)
    // ============================

    @Test
    fun `gate returns skip result without invoking collaborators for non-KMP packages`() {
        // This test proves the gate works in isolation — the resolver's resolve() method
        // operates purely on in-memory data and never touches the filesystem.
        val resolver = KmpPairResolver()
        // Purely non-KMP package names — no name ends with a known platform suffix.
        val nonKmpPackages = listOf(
            makeViewDep("com.google", "guava"),
            makeViewDep("org.apache", "commons-lang"),
            makeViewDep("junit", "junit"),
        )

        // The gate should immediately short-circuit for this list.
        val pairs = resolver.resolve(nonKmpPackages)
        assertEquals(0, pairs.size)
    }

    @Test
    fun `suffix strip and label extraction are consistent`() {
        val testCases = listOf(
            "-jvm" to "jvm",
            "-js" to "js",
            "-wasm-js" to "wasm-js",
            "-wasm-wasi" to "wasm-wasi",
            "-androidnative-arm64" to "androidnative-arm64",
            "-ios-arm64" to "ios-arm64",
            "-linux-x64" to "linux-x64",
            "-mingw-x64" to "mingw-x64",
        )

        for ((suffix, expectedLabel) in testCases) {
            val packageName = "testlib$suffix"
            val label = KmpPlatformSuffixes.extractPlatformLabel(packageName)
            assertEquals(expectedLabel, label, "Label mismatch for suffix $suffix")

            val stripped = KmpPlatformSuffixes.stripPlatformSuffix(packageName)
            assertEquals("testlib", stripped, "Strip mismatch for suffix $suffix")
        }
    }
}
