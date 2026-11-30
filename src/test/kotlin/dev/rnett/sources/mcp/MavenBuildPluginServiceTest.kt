package dev.rnett.sources.mcp

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.model.config.RepositoryConfiguration
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MavenBuildPluginServiceTest {

    @TempDir
    lateinit var tempDir: Path

    private fun managedInfo(files: List<Path> = emptyList()): Analyzer.ManagedFileInfo {
        val pm = mockk<org.ossreviewtoolkit.analyzer.PackageManager>()
        every { pm.descriptor.id } returns "Maven"
        return Analyzer.ManagedFileInfo(tempDir.toFile(), if (files.isEmpty()) emptyMap() else mapOf(pm to files.map { it.toFile() }), RepositoryConfiguration())
    }

    @Test
    fun parsesExtensionsXml() {
        val svc = MavenBuildPluginService(maxParsedCoordinates = 10)
        val extFile = tempDir.resolve("extensions.xml").apply {
            writeText("""
                <extensions>
                    <extension><groupId>com.example</groupId><artifactId>my-extension</artifactId><version>1.2.3</version></extension>
                </extensions>
            """.trimIndent())
        }
        val out = mutableMapOf<String, String>()
        svc.parseExtensionsXml(extFile, out)
        assertEquals("1.2.3", out["com.example:my-extension"])
    }

    @Test
    fun parsesPomBuildPlugins() {
        val svc = MavenBuildPluginService(maxParsedCoordinates = 10)
        val pom = tempDir.resolve("pom.xml").apply {
            writeText("""
                <project><build><plugins>
                    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-compiler-plugin</artifactId><version>3.11.0</version></plugin>
                    <plugin><artifactId>my-plugin</artifactId></plugin>
                </plugins></build></project>
            """.trimIndent())
        }
        val out = mutableMapOf<String, String>()
        svc.parsePomBuildPlugins(pom, out)
        assertTrue(out.containsKey("org.apache.maven.plugins:maven-compiler-plugin"))
        assertTrue(out.containsKey("org.apache.maven.plugins:my-plugin"))
        assertEquals("1.0.0", out["org.apache.maven.plugins:my-plugin"])
    }

    @Test
    fun boundedMapRespected() = runTest {
        val svc = MavenBuildPluginService(maxParsedCoordinates = 1)
        val pom = tempDir.resolve("pom.xml").apply {
            writeText("""
                <project><build><plugins>
                    <plugin><groupId>a</groupId><artifactId>p1</artifactId><version>1.0</version></plugin>
                    <plugin><groupId>a</groupId><artifactId>p2</artifactId><version>1.0</version></plugin>
                </plugins></build></project>
            """.trimIndent())
        }
        val result = svc.discover(tempDir, managedInfo(listOf(pom)))
        assertTrue(result.size <= 1)
    }

    @Test
    fun discoverViaManagedFilesAndExtensionsXml() = runTest {
        val svc = MavenBuildPluginService(maxParsedCoordinates = 10)
        tempDir.resolve(".mvn").createDirectories()
        tempDir.resolve(".mvn/extensions.xml").writeText("""
            <extensions><extension><groupId>com.example</groupId><artifactId>ext1</artifactId><version>2.0</version></extension></extensions>
        """.trimIndent())
        val pom = tempDir.resolve("pom.xml").apply {
            writeText("<project><build><plugins><plugin><groupId>g</groupId><artifactId>art</artifactId><version>1.0</version></plugin></plugins></build></project>")
        }
        val pkgs = svc.discover(tempDir, managedInfo(listOf(pom)))
        assertTrue(pkgs.any { it.id.name == "ext1" })
        assertTrue(pkgs.any { it.id.name == "art" })
    }

    @Test
    fun extensionsKeepMavenCentralSourcesUrl() = runTest {
        val svc = MavenBuildPluginService(maxParsedCoordinates = 10)
        tempDir.resolve(".mvn").createDirectories()
        tempDir.resolve(".mvn/extensions.xml").writeText("""
            <extensions><extension><groupId>com.example</groupId><artifactId>ext1</artifactId><version>2.0</version></extension></extensions>
        """.trimIndent())
        val pkgs = svc.discover(tempDir, managedInfo())
        val ext = pkgs.single { it.id.name == "ext1" }
        assertEquals("https://repo1.maven.org/maven2/com/example/ext1/2.0/ext1-2.0-sources.jar", ext.sourceArtifact.url)
    }

    @Test
    fun uncRejected() {
        val svc = MavenBuildPluginService(maxParsedCoordinates = 10)
        val file = tempDir.resolve("extensions.xml").apply {
            writeText("<extensions><extension><groupId>\\\\\\\\evil</groupId><artifactId>bad</artifactId></extension></extensions>")
        }
        val out = mutableMapOf<String, String>()
        svc.parseExtensionsXml(file, out)
        assertTrue(out.isEmpty())
    }
}
