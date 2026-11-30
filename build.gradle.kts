//import org.jetbrains.kotlin.powerassert.gradle.PowerAssertGradleExtension

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
//    alias(libs.plugins.kotlin.power.assert)
    application
    `maven-publish`
    alias(libs.plugins.buildconfig)
    alias(libs.plugins.vanniktech.maven.publish)
    alias(libs.plugins.shadow)
    `java-test-fixtures`
    `jvm-test-suite`
}

repositories {
    mavenCentral()
    maven("https://repo.gradle.org/gradle/libs-releases")
}

application {
    mainClass.set("dev.rnett.sources.mcp.SourcesMcpServerKt")
    applicationDefaultJvmArgs = listOf(
        "-Xmx1024m",
        "-Xms256m"
    )
}

val updateToolsList = tasks.register<JavaExec>("updateToolsList") {
    inputs.files(sourceSets.main.get().runtimeClasspath).withPathSensitivity(PathSensitivity.NONE)
    inputs.files(sourceSets.main.get().kotlin).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(project.rootDir.resolve("docs/tools"))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("dev.rnett.sources.mcp.UpdateTools")
    args = listOf(project.rootDir.absolutePath)
    systemProperty("SOURCES_MCP_LOG_DIR", layout.buildDirectory.dir("tool-docs-logs").get().asFile.absolutePath)
}

val verifyToolsList = tasks.register<JavaExec>("verifyToolsList") {
    inputs.files(sourceSets.main.get().runtimeClasspath).withPathSensitivity(PathSensitivity.NONE)
    inputs.files(sourceSets.main.get().kotlin).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(project.rootDir.resolve("docs/tools")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(project.rootDir.resolve("mkdocs.yml")).withPathSensitivity(PathSensitivity.RELATIVE)
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("dev.rnett.sources.mcp.UpdateTools")
    args = listOf(project.rootDir.absolutePath, "--verify")
    systemProperty("SOURCES_MCP_LOG_DIR", layout.buildDirectory.dir("tool-docs-logs").get().asFile.absolutePath)
}

/**
 * Resolves a shell able to run POSIX `sh` scripts on this machine.
 *
 * Prefers Git for Windows bash, then any real `sh.exe`/`bash.exe` on PATH
 * (skipping the WSL launcher `C:\Windows\System32\bash.exe` and WindowsApps
 * stubs, which are not functional shells), and falls back to `sh`/`bash` on
 * PATH. Resolution happens at configuration time so the result is a plain
 * string and stays configuration-cache compatible.
 */
fun resolveScriptShell(providerFactory: org.gradle.api.provider.ProviderFactory): String {
    val gitBashCandidates = listOf(
        "C:\\Program Files\\Git\\bin\\bash.exe",
        "C:\\Program Files\\Git\\usr\\bin\\bash.exe",
        "C:\\Program Files (x86)\\Git\\bin\\bash.exe"
    )
    for (candidate in gitBashCandidates) {
        if (File(candidate).isFile) return candidate
    }
    val pathValue = providerFactory.environmentVariable("PATH").getOrElse("")
    for (exe in listOf("sh.exe", "bash.exe")) {
        for (dir in pathValue.split(";").map { it.trim().trim('"') }.filter { it.isNotBlank() }) {
            val candidate = File(dir, exe)
            if (candidate.isFile) {
                val lower = candidate.absolutePath.lowercase()
                if (lower.startsWith("c:\\windows\\system32\\bash.exe") ||
                    lower.startsWith("c:\\windows\\system32\\sh.exe") ||
                    lower.contains("windowsapps")
                ) {
                    continue
                }
                return candidate.absolutePath
            }
        }
    }
    return if (providerFactory.systemProperty("os.name").getOrElse("").lowercase().contains("win")) "sh" else "bash"
}

/**
 * FullPath coverage accounting gate.
 *
 * Depends on `integrationTest` and runs `scripts/count-full-path.sh`, which
 * counts `executed = @Tag("full-path-coverage")` tests whose method name
 * matches `*FullPath*SyncIntegrationTest` with JUnit `executed == true`
 * (excluding `@Tag("gated-fallback")` per the accounting rule), writes
 * `build/coverage/full-path-count.json`, and fails when
 * `executed < 9` or `executed != expectedCoveredInThisRun`.
 * `expectedCoveredInThisRun` precedence: `-PfullPathExpectedCount` /
 * `FULL_PATH_EXPECTED` if supplied, else the parsed integrationTest XML
 * testcase count, else a `grep -r '@Tag("full-path-coverage")'` over the
 * integrationTest sources. Run with `--info` logging for full diagnostics.
 */
val countFullPathCoverage = tasks.register<Exec>("countFullPathCoverage") {
    group = "verification"
    description = "Counts FullPath e2e coverage from integrationTest results and enforces the FullPath coverage gate. Depends on integrationTest; fails when executed < 9 or executed != expectedCoveredInThisRun."

    dependsOn(testing.suites.named("integrationTest"))

    val resultsDir = layout.buildDirectory.dir("test-results/integrationTest")
    val coverageJson = layout.buildDirectory.file("coverage/full-path-count.json")
    val scriptFile = rootDir.resolve("scripts").resolve("count-full-path.sh")
    val shell = resolveScriptShell(providers)
    val expected = providers.gradleProperty("fullPathExpectedCount")
        .orElse(providers.environmentVariable("FULL_PATH_EXPECTED"))
        .getOrElse("").trim()

    inputs.dir(resultsDir)
    inputs.file(scriptFile)
    outputs.file(coverageJson)

    workingDir(rootDir)

    val commandLineArgs = buildList {
        add(shell)
        add(scriptFile.absolutePath)
        add("--results-dir")
        add(resultsDir.get().asFile.absolutePath)
        add("--exclude-tag")
        add("gated-fallback")
        if (expected.isNotEmpty()) {
            add("--expected")
            add(expected)
        }
    }
    commandLine(commandLineArgs)
}

tasks.check {
    dependsOn(verifyToolsList)
}

val zipSkills = tasks.register<Zip>("zipSkills") {
    from("src/main/skills")
    archiveFileName.set("skills.zip")
    destinationDirectory.set(layout.buildDirectory.dir("generated/resources/skills"))
}

sourceSets {
    main {
        resources {
            srcDir(zipSkills.map { it.destinationDirectory.get() })
        }
    }
}

dependencies {
    api(libs.gradle.tooling.api)

    api(libs.caffeine)
    api(libs.commons.io)

    api(libs.kotlin.reflect)
    api(libs.kotlinx.serialization.json)

    api(libs.kotlinx.coroutines.core)
    api(libs.mcp.sdk)
    api(libs.logback.classic)

    api(libs.ort.model)
    api(libs.ort.analyzer)
    api(libs.ort.downloader)
    api(libs.bundles.ort.plugins.packagemanagers)
    api(libs.bundles.ort.plugins.versioncontrolsystems)

    testImplementation(libs.mcp.sdk.testing)

    testFixturesApi(project(":"))
    testFixturesApi(libs.ort.model)
    testFixturesApi(libs.ort.analyzer)
    testFixturesApi(libs.ort.downloader)
    testFixturesApi(libs.bundles.ort.plugins.packagemanagers)
    testFixturesApi(libs.bundles.ort.plugins.versioncontrolsystems)
    testFixturesApi(libs.kotlin.test)
    testFixturesApi(libs.kotlinx.coroutines.test)
    testFixturesApi(libs.junit.jupiter)
    testFixturesApi(libs.mockk)
}

kotlin {
    jvmToolchain(25)

    compilerOptions {
        freeCompilerArgs.addAll(
            "-Xannotation-default-target=param-property",
            "-Xcontext-parameters",
            "-opt-in=kotlin.concurrent.atomics.ExperimentalAtomicApi"
        )
    }
}

val isCI = providers.environmentVariable("CI").orNull != null

testing {
    suites {
        register<JvmTestSuite>("integrationTest") {
            dependencies {
                implementation(project())
                implementation(project.dependencies.testFixtures(project()))
                implementation(libs.mcp.sdk.testing)
            }


            targets {
                all {
                    testTask.configure {
                        // Each fork drives package managers, Gradle builds and archive extraction, and
                        // the antivirus scans all of that I/O, so a fork costs far more than one core.
                        // A quarter of the cores leaves the machine usable while the suite runs.
                        maxParallelForks = if (isCI) 3 else (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 4)
                        environment(
                            "SOURCES_MCP_WORKING_DIR",
                            layout.buildDirectory.dir("test-workdir").get().asFile.absolutePath,
                        )
                        // Not shouldRunAfter: with parallel execution Gradle ignores it and runs both suites at once.
                        mustRunAfter("test")
                        maxHeapSize = "1g"
                    }
                }
            }
        }
    }
}

tasks.test {
    if (isCI) {
        systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", "4")
    } else {
        systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", "10")
    }
    maxHeapSize = "2g"
}

tasks.withType<Test>().all {
    jvmArgs("--add-modules", "jdk.incubator.vector")
    useJUnitPlatform()
    systemProperty("SOURCES_MCP_LOG_DIR", layout.buildDirectory.dir("test-logs").get().asFile.absolutePath)
    systemProperty("docs.updateSnapshots", System.getProperty("docs.updateSnapshots"))
}

tasks.named("check") {
    dependsOn(testing.suites.named("integrationTest"))
}

tasks.named<UpdateDaemonJvm>("updateDaemonJvm") {
    languageVersion = JavaLanguageVersion.of(25)
}

buildConfig {
    sourceSets.named("testFixtures") {
        useKotlinOutput { internalVisibility = false }
        buildConfigField("KOTLIN_VERSION", libs.versions.kotlin.get())
        buildConfigField("KOTLINX_SERIALIZATION_VERSION", libs.versions.kotlinxSerializationJson.get())
        buildConfigField("SLF4J_VERSION", libs.versions.slf4j.get())
        buildConfigField("GUAVA_VERSION", libs.versions.guava.get())
        buildConfigField("JUNIT_JUPITER_VERSION", libs.versions.junit.jupiter.get())
        buildConfigField("COMPOSE_VERSION", libs.versions.jetbrains.compose.get())
        buildConfigField("GRADLE_VERSION", libs.versions.gradleToolingApi.get())
        buildConfigField("AGP_9_VERSION", libs.versions.agp9.get())
        buildConfigField("ANDROIDX_COMPOSE_VERSION", libs.versions.androidxCompose.get())
        buildConfigField("ANDROID_COMPILE_SDK", "35")
        buildConfigField("ANDROID_MIN_SDK", "24")
        buildConfigField("ANDROID_TARGET_SDK", "35")
        buildConfigField("ANDROIDX_ACTIVITY_COMPOSE_VERSION", libs.versions.androidxActivityCompose.get())
    }
    packageName("dev.rnett.sources.mcp")
    buildConfigField("GRADLE_VERSION", libs.versions.gradleToolingApi.get())
    buildConfigField("APP_VERSION", provider { "${project.version}" })

// Ensure build is re-run if init scripts, skills, or bundled jars change
    project.tasks.matching { it.name == "generateBuildConfig" }.configureEach {
        inputs.dir("src/main/resources")
        inputs.dir("src/main/skills")
    }
}

tasks.shadowJar {
    archiveClassifier = ""
    isZip64 = true
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
    manifest {
        attributes("Add-Modules" to "jdk.incubator.vector")
    }
}

tasks.jar {
    archiveClassifier = "single"
    manifest {
        attributes("Add-Modules" to "jdk.incubator.vector")
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    coordinates(group.toString(), project.name, project.version.toString())

    signAllPublications()

    pom {
        name.set("Sources MCP")
        description.set("A MCP server for sources, including dependencies.")
        inceptionYear.set("2025")
        url.set("https://sources-mcp.rnett.dev/")
        this.licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("rnett")
                name.set("Ryan Nett")
                url.set("https://github.com/rnett/")
            }
        }
        scm {
            url.set("https://github.com/rnett/sources-mcp/")
            connection.set("scm:git:git://github.com/rnett/sources-mcp.git")
            developerConnection.set("scm:git:ssh://git@github.com/rnett/sources-mcp.git")
        }
    }
}
java {
    withSourcesJar()
    withJavadocJar()
}

publishing {
    publications {
        register<MavenPublication>("shadow") {
            from(components["shadow"])
            artifact(tasks.kotlinSourcesJar)
            artifact(tasks.named("javadocJar"))
        }
    }
}

//allprojects {
//    @OptIn(ExperimentalKotlinGradlePluginApi::class)
//    plugins.withType<org.jetbrains.kotlin.powerassert.gradle.PowerAssertGradlePlugin> {
//        configure<PowerAssertGradleExtension> {
//            functions = listOf(
//                "kotlin.assert",
//                // kotlin.test
//                "kotlin.test.assertTrue",
//                "kotlin.test.assertEquals",
//                "kotlin.test.assertNotEquals",
//                "kotlin.test.assertNull",
//                "kotlin.test.assertNotNull",
//                "kotlin.test.assertFails",
//                "kotlin.test.assertFailsWith",
//                "kotlin.test.assertContains",
//                "kotlin.test.assertContentEquals",
//                "kotlin.test.assertIs",
//                "kotlin.test.assertIsNot",
//                "kotlin.test.assertSame",
//                "kotlin.test.assertNotSame",
//            )
//        }
//    }
//}