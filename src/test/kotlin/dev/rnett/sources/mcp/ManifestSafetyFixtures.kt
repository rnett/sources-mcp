package dev.rnett.sources.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Shared fixtures for the manifest-deserialization safety parity contract.
 *
 * Both parsers govern the same safety domain, but with intentionally different JSON strictness:
 * `SourcesViewService.scanViewManifests` is strict (`SourcesViewService.kt:59`) while
 * `CasGarbageCollector` is lenient (`ignoreUnknownKeys=true`, `CasGarbageCollector.kt:51`).
 * These fixtures are shared so both test suites exercise byte-identical inputs.
 */
internal object ManifestSafetyFixtures {

    private val json = Json

    /**
     * Schema-invalid-but-parseable manifests that MUST be rejected by BOTH parsers:
     * `scanViewManifests` excludes the view and `collectUnderBarrier` aborts the cycle.
     * Each fails `ViewManifest` decoding (missing required fields or wrong field types),
     * independent of parser strictness.
     */
    val sharedMalformedManifests: List<String> = listOf(
        "{}",
        """{"projectRoot":123}""",
        """{"projectRoot":"//x"}""",
    )

    /**
     * A fully schema-valid manifest with one extra unknown field (`"unknown":"x"`).
     *
     * This demonstrates the documented divergence, NOT a parity failure: the strict scan parser
     * rejects it while the lenient GC parser accepts/ignores it (design.md § JSON Strictness and
     * Unknown-Field Handling; Invariant #32).
     *
     * Values are embedded through `JsonObject` so platform-specific `projectRoot` values
     * (e.g. Windows backslashes) are escaped correctly.
     */
    fun validManifestWithUnknownField(
        projectRoot: String,
        casKeys: List<String> = emptyList(),
    ): String {
        val dependencies = casKeys.mapIndexed { index, key ->
            buildJsonObject {
                put("id", "Maven:example:dependency-$index:1.0")
                put("casKey", key)
                put("ecosystem", "Maven")
                put("namespace", "example")
                put("name", "dependency-$index")
                put("version", "1.0")
            }
        }
        val root = buildJsonObject {
            put("sessionId", "fixture-session")
            put("timestamp", "2026-08-03T12:00:00Z")
            put("projectRoot", projectRoot)
            putJsonArray("scopes") {}
            put("depHash", "fixture-hash")
            putJsonArray("dependencies") {
                dependencies.forEach { add(it) }
            }
            putJsonArray("failedDependencies") {}
            put("unknown", "x")
        }
        return json.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), root)
    }
}
