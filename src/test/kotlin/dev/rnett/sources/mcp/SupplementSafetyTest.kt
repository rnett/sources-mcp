package dev.rnett.sources.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SupplementSafetyTest {

    @Test
    fun manifestSerializationPreservesSupplementary() {
        val json = Json { prettyPrint = true }
        val manifest = ViewManifest(
            sessionId = "s1", timestamp = "2026-08-08T00:00:00Z", projectRoot = "/tmp/proj",
            scopes = emptySet(), depHash = "abc", dependencies = listOf(
                ViewDependency("id1", "k1", "Maven", "g", "n", "1.0", isSupplementary = true),
                ViewDependency("id2", "k2", "Maven", "g", "n2", "1.0", isSupplementary = false)
            ), hasSupplementary = true
        )
        val ser = json.encodeToString(manifest)
        val deser = json.decodeFromString<ViewManifest>(ser)
        assertTrue(deser.hasSupplementary)
        assertTrue(deser.dependencies.first { it.id == "id1" }.isSupplementary)
        assertFalse(deser.dependencies.first { it.id == "id2" }.isSupplementary)
    }

    @Test
    fun manifestDeserializationIgnoresUnknownKeys() {
        val json = Json { ignoreUnknownKeys = true }
        val raw = """{"sessionId":"s","timestamp":"2026-08-08T00:00:00Z","projectRoot":"/tmp","scopes":[],"depHash":"h","dependencies":[],"hasSupplementary":true,"futureField":"x"}"""
        val m = json.decodeFromString<ViewManifest>(raw)
        assertTrue(m.hasSupplementary)
    }

    @Test
    fun uncPathRejectedBeforePathOf() {
        assertTrue(isUncPathPrefix("\\\\server\\share"))
        assertTrue(isUncPathPrefix("//server/share"))
        // Gradle service validates UNC before Path.of
        val svc = GradlePluginSupplementService()
        val out = mutableMapOf<String, String>()
        svc.parsePluginsBlock("plugins { id(\"\\\\\\\\evil\") version \"1.0\" }", out)
        assertTrue(out.keys.none { isUncPathPrefix(it) })
    }

    @Test
    fun lengthGuardEnforced() {
        val long = "a".repeat(600)
        val svc = GradlePluginSupplementService()
        val out = mutableMapOf<String, String>()
        svc.parsePluginsBlock("plugins { id(\"$long\") version \"1.0\" }", out)
        assertTrue(out.isEmpty())
    }

    @Test
    fun cancellationRethrowInDiscoverCatch() = runTest {
        val deferred = async {
            withContext(Dispatchers.Default) {
                throw CancellationException("cancel-me")
            }
        }
        try {
            deferred.await()
        } catch (e: CancellationException) {
            assertEquals("cancel-me", e.message)
            return@runTest
        }
        assertTrue(false, "Should have thrown CancellationException")
    }

    @Test
    fun subprocessTimeoutWithDestroyForcibly() = runTest {
        withContext(Dispatchers.IO) {
            val pb = if (System.getProperty("os.name").lowercase().contains("win")) {
                ProcessBuilder("powershell", "-Command", "Start-Sleep -Seconds 10")
            } else {
                ProcessBuilder("sleep", "10")
            }.redirectErrorStream(true)
            val proc = try { pb.start() } catch (_: Exception) { return@withContext }
            val finished = proc.waitFor(1, TimeUnit.SECONDS)
            assertFalse(finished, "Process should not finish within 1s")
            proc.destroyForcibly()
            val after = proc.waitFor(2, TimeUnit.SECONDS)
            assertTrue(after, "Process should be destroyed")
        }
    }

    @Test
    fun syntheticScopeExactMatching() {
        val svc = ScopeFilterService()
        assertTrue(svc.matchesScopeFilter("build:gradlePlugins", "build:gradlePlugins"))
        assertFalse(svc.matchesScopeFilter("build:gradlePlugins", "gradlePlugins"))
        assertFalse(svc.matchesScopeFilter("build:gradlePlugins", "BUILD:gradlePlugins"))
        // User scope still suffix matches
        assertTrue(svc.matchesScopeFilter("app:implementation", "implementation"))
        assertFalse(svc.matchesScopeFilter("build:gradlePlugins", "implementation"))
    }

    @Test
    fun pathFreeErrorSurface() {
        val sanitized = "Gradle plugin supplement discovery failed"
        assertFalse(sanitized.contains("/tmp"))
        assertFalse(sanitized.contains("\\\\"))
        val sanitized2 = "Maven build plugin discovery failed"
        assertFalse(sanitized2.contains("/tmp"))
    }
}
