package dev.rnett.sources.mcp

import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

fun createNpmProject(dir: Path, name: String, dependency: Pair<String, String>) {
    dir.createDirectories()
    val (depName, depVersion) = dependency
    dir.resolve("package.json").writeText(
        """
        {
          "name": "$name",
          "version": "1.0.0",
          "dependencies": {
            "$depName": "$depVersion"
          }
        }
        """.trimIndent()
    )
    dir.resolve("package-lock.json").writeText(
        """
        {
          "name": "$name",
          "version": "1.0.0",
          "lockfileVersion": 2,
          "requires": true,
          "packages": {
            "": {
              "name": "$name",
              "version": "1.0.0",
              "dependencies": {
                "$depName": "$depVersion"
              }
            },
            "node_modules/$depName": {
              "version": "$depVersion",
              "resolved": "https://registry.npmjs.org/$depName/-/$depName-$depVersion.tgz"
            }
          },
          "dependencies": {
            "$depName": {
              "version": "$depVersion",
              "resolved": "https://registry.npmjs.org/$depName/-/$depName-$depVersion.tgz"
            }
          }
        }
        """.trimIndent()
    )
}

/**
 * Creates a project directory beneath the process-level integration-test working directory.
 *
 * The environment variable is immutable for the JVM fork; isolation comes from this unique child directory.
 */
fun createUniqueIntegrationProject(testName: String): Path {
    val workingDir = SourcesMcpEnvironment.fromEnv().workingDir
    return workingDir.resolve("$testName-${UUID.randomUUID()}").also { it.createDirectories() }
}

fun createGradleProject(dir: Path, name: String, dependency: String) {
    dir.createDirectories()
    dir.resolve("settings.gradle").writeText("rootProject.name = '$name'")
    dir.resolve("build.gradle").writeText(
        """
            plugins {
                id 'java'
            }
            repositories {
                mavenCentral()
            }
            dependencies {
                implementation '$dependency'
            }
            """.trimIndent()
    )
}
