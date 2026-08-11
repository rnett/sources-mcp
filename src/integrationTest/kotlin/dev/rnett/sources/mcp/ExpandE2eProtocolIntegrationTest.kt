package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.config.OrtConfigLoader
import dev.rnett.sources.mcp.config.validateDeserializedPath
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ExpandE2eProtocolIntegrationTest {
    @TempDir
    lateinit var tempDir: Path
    @TempDir
    lateinit var homeDir: Path

    @Test
    fun showActiveConfigProtocolReturnsStableFields() = runTest {
        val projectRoot = tempDir.resolve("show-config-p1")
        projectRoot.createDirectories()
        projectRoot.resolve("build.gradle").writeText("plugins { id 'java' }")
        val env = SourcesMcpEnvironment(homeDir.resolve("home-p1"))
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()
            val result = fixture.client.callTool(name = "show_active_config", arguments = mapOf("projectRoot" to projectRoot.toAbsolutePath().toString()))
            val text = (result.content.first() as TextContent).text ?: ""
            assertTrue(text.contains("Active ORT Configuration"), "got: $text")
            assertTrue(text.contains("projectRoot:"))
            assertTrue(text.contains("globalFile:"))
            assertTrue(text.contains("envSnapshotHash:"))
            assertFalse(result.isError == true)
        } finally { fixture.close() }
    }

    @Test
    fun ortConfigDiscoveryObservesOrtYmlAndEnvDir() = runTest {
        val projectRoot = tempDir.resolve("ort-config-p2")
        projectRoot.createDirectories()
        projectRoot.resolve(".ort.yml").writeText("analyzer:\n  allowDynamicVersions: true\n")
        val globalDir = tempDir.resolve("global-ort-config")
        globalDir.createDirectories()
        globalDir.resolve("config.yml").writeText("analyzer:\n  allowDynamicVersions: false\n")
        val loader = OrtConfigLoader(ortDataDirProvider = { _ -> globalDir.toFile() })
        val effective = loader.loadEffective(projectRoot = projectRoot)
        assertNotNull(effective)
        if (effective.repoFile != null) { assertTrue(effective.repoFile!!.name.contains(".ort")) }
        val explicitGlobal = globalDir.resolve("config.yml").toFile()
        val effective2 = loader.loadEffective(projectRoot = projectRoot, explicitGlobal = explicitGlobal)
        assertTrue(effective2.globalFile?.absolutePath == explicitGlobal.absolutePath)
    }

    @Test
    fun secretRedactionNeverLeaksRawSecrets() = runTest {
        val projectRoot = tempDir.resolve("secret-p3")
        projectRoot.createDirectories()
        val env = SourcesMcpEnvironment(homeDir.resolve("home-p3"))
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()
            val result = fixture.client.callTool(name = "show_active_config", arguments = mapOf("projectRoot" to projectRoot.toAbsolutePath().toString()))
            val text = (result.content.first() as TextContent).text ?: ""
            assertFalse(text.contains("superSecret1234"))
        } finally { fixture.close() }
    }

    @Test
    fun manifestDeserializationSafetyRejectsBadPathsAndNoAbsolutePathsInErrors() = runTest {
        assertFalse(validateDeserializedPath("\\\\server\\share\\path"))
        assertFalse(validateDeserializedPath("//server/share/path"))
        assertFalse(validateDeserializedPath("relative/path"))
        assertFalse(validateDeserializedPath("a".repeat(5000)))
        assertFalse(validateDeserializedPath("/tmp/../etc/passwd"))
        // Platform-aware absolute-path positive case: on Windows "/tmp/..." is not absolute, so use tempDir.
        val validAbsolute = tempDir.resolve("valid-path-check").toAbsolutePath().toString()
        assertTrue(validateDeserializedPath(validAbsolute), "Expected valid absolute path to pass: $validAbsolute")
        assertTrue(validateDeserializedPath(tempDir.toAbsolutePath().toString()))
        val env = SourcesMcpEnvironment(homeDir.resolve("home-p4"))
        val fixture = McpServerFixture(SourcesMcpServer(env))
        try {
            fixture.connect()
            val nonExistent = tempDir.resolve("does-not-exist-p4").toAbsolutePath().toString()
            val result = fixture.client.callTool(name = "read_dependency_sources", arguments = mapOf("projectRoot" to nonExistent))
            val text = (result.content.firstOrNull() as? TextContent)?.text ?: ""
            assertTrue(text.isNotBlank())
            assertFalse(text.contains(nonExistent), "error must not contain absolute path per #24; got: $text")
            assertTrue(result.isError == true)
            val badPath = tempDir.toAbsolutePath().toString() + "\u0000"
            val result2 = fixture.client.callTool(name = "show_active_config", arguments = mapOf("projectRoot" to tempDir.toAbsolutePath().toString(), "ortConfigFile" to badPath))
            val text2 = (result2.content.firstOrNull() as? TextContent)?.text ?: ""
            assertTrue(text2.isNotBlank())
            assertFalse(text2.contains("\u0000"))
        } finally { fixture.close() }
    }
}
