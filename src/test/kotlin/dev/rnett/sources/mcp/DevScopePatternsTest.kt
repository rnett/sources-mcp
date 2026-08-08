package dev.rnett.sources.mcp

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DevScopePatternsTest {

    @Test
    fun `npm fixture classifies devDependencies as dev and dependencies as production`() {
        val packageJson = resourceText("dev-scope-fixtures/npm/package.json")

        // The fixture declares both a production scope and a named dev scope.
        assertTrue(packageJson.contains("\"dependencies\""))
        assertTrue(packageJson.contains("\"devDependencies\""))

        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.NPM, "dependencies"))
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.NPM, "devDependencies"))
        assertTrue(DevScopePatterns.hasNamedDevScope(DevScopePatterns.Ecosystem.NPM))
    }

    @Test
    fun `gradle fixture classifies test development and testFixtures scopes as dev`() {
        val buildFile = resourceText("dev-scope-fixtures/gradle/build.gradle.kts")
        val configurations = extractGradleConfigurations(buildFile).toSet()

        assertTrue(configurations.contains("implementation"))
        assertEquals(
            setOf("testImplementation", "testRuntimeOnly", "testCompileOnly", "developmentOnly", "testFixtures"),
            configurations.filter { DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, it) }.toSet(),
        )
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "implementation"))
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "testImplementationClasspath"))
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "testFixturesApi"))
        assertTrue(DevScopePatterns.hasNamedDevScope(DevScopePatterns.Ecosystem.GRADLE))
    }

    @Test
    fun `maven fixture classifies test as dev and compile as production`() {
        val pom = resourceText("dev-scope-fixtures/maven/pom.xml")
        val scopes = extractMavenScopes(pom).toSet()

        assertTrue(scopes.contains("compile"))
        assertEquals(
            setOf("test", "provided"),
            scopes.filter { DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.MAVEN, it) }.toSet(),
        )
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.MAVEN, "compile"))
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.MAVEN, "runtime"))
        assertTrue(DevScopePatterns.hasNamedDevScope(DevScopePatterns.Ecosystem.MAVEN))
    }

    @Test
    fun `pip fixture targets extras and markers and has no named dev scope`() {
        val requirements = resourceText("dev-scope-fixtures/pip/requirements.txt")

        assertTrue(requirements.contains("[security]"), "Pip fixture must exercise extras")
        assertTrue(requirements.contains("[fast,secure]"), "Pip fixture must exercise multiple extras")
        assertTrue(requirements.contains("python_version"), "Pip fixture must exercise markers")

        assertFalse(DevScopePatterns.hasNamedDevScope(DevScopePatterns.Ecosystem.PIP))
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.PIP, "devDependencies"))
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.PIP, "test"))
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.PIP, "runtime"))
    }

    @Test
    fun `pattern table matches documented dev scopes and their variants`() {
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.NPM, "devDependencies"))
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.NPM, "dependencies"))
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.NPM, "peerDependencies"))

        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "testImplementation"))
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "testRuntimeOnly"))
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "testCompile"))
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "testCompileClasspath"))
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "developmentOnly"))
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "testFixtures"))
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "implementation"))
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.GRADLE, "runtimeOnly"))

        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.MAVEN, "test"))
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.MAVEN, "provided"))
        assertTrue(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.MAVEN, "system"))
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.MAVEN, "compile"))
        assertFalse(DevScopePatterns.isDevScope(DevScopePatterns.Ecosystem.MAVEN, "runtime"))
    }

    private fun resourceText(path: String): String =
        checkNotNull(javaClass.classLoader.getResourceAsStream(path)) { "missing fixture: $path" }
            .bufferedReader()
            .readText()

    private fun extractGradleConfigurations(buildFile: String): List<String> =
        Regex("""^\s*([a-zA-Z][a-zA-Z0-9]*)\(.*\)\s*$""", RegexOption.MULTILINE)
            .findAll(buildFile)
            .map { it.groupValues[1] }
            .toList()

    private fun extractMavenScopes(pom: String): List<String> =
        Regex("""<scope>([^<]+)</scope>""")
            .findAll(pom)
            .map { it.groupValues[1] }
            .toList()
}
