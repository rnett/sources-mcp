package dev.rnett.sources.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

fun ProjectFixture.bundler(block: BundlerBuilder.() -> Unit) {
    BundlerBuilder(this).apply(block).build()
}

class BundlerBuilder(private val fixture: ProjectFixture) {
    private var sourceUrl = "https://rubygems.org"
    private val gems = mutableListOf<Pair<String, String>>()
    fun source(url: String) { sourceUrl = url }
    fun gem(name: String, version: String) { gems += name to version }
    fun build() {
        val gemLines = gems.joinToString("\n") { (n, v) -> "gem '" + n + "', '" + v + "'" }
        fixture.file("Gemfile", "source '" + sourceUrl + "'\n" + gemLines + "\n")
        val specs = gems.joinToString("\n") { (n, v) -> "    " + n + " (" + v + ")" }
        val deps = gems.joinToString("\n") { (n, v) -> "  " + n + " (= " + v + ")" }
        fixture.file("Gemfile.lock", "GEM\n  remote: " + sourceUrl + "/\n  specs:\n" + specs + "\n\nPLATFORMS\n  ruby\n\nDEPENDENCIES\n" + deps + "\n\nBUNDLED WITH\n   2.4.22\n")
    }
}

fun ProjectFixture.composer(block: ComposerBuilder.() -> Unit) {
    ComposerBuilder(this).apply(block).build()
}

class ComposerBuilder(private val fixture: ProjectFixture) {
    private var packageName = "test/test"
    private var packageVersion = "1.0.0"
    private val requires = mutableMapOf<String, String>()
    private val requiresDev = mutableMapOf<String, String>()
    fun packageName(name: String) { packageName = name }
    fun version(version: String) { packageVersion = version }
    fun require(name: String, constraint: String) { requires[name] = constraint }
    fun requireDev(name: String, constraint: String) { requiresDev[name] = constraint }
    fun build() {
        val requireJson = requires.entries.joinToString(",\n        ") { (k, v) -> "\"" + k + "\": \"" + v + "\"" }
        val devJson = if (requiresDev.isEmpty()) "" else ",\n        \"require-dev\": {\n        " + requiresDev.entries.joinToString(",\n        ") { (k, v) -> "\"" + k + "\": \"" + v + "\"" } + "\n        }"
        fixture.file("composer.json", "{\n  \"name\": \"" + packageName + "\",\n  \"version\": \"" + packageVersion + "\",\n  \"require\": {\n    " + requireJson + "\n  }" + devJson + "\n}\n")
        val allRequires = requires + requiresDev
        val lockPackages = allRequires.entries.joinToString(",\n        ") { (n, v) ->
            val clean = v.trimStart('^', '~', '>', '<', '=', ' ').ifBlank { "1.0.0" }
            "{\n  \"name\": \"" + n + "\",\n  \"version\": \"" + clean + ".0\",\n  \"source\": { \"type\": \"git\", \"url\": \"https://github.com/example/" + n + "\", \"reference\": \"abc123\" },\n  \"dist\": { \"type\": \"zip\", \"url\": \"https://example.com/" + n + ".zip\", \"reference\": \"abc123\", \"shasum\": null },\n  \"require\": {}, \"license\": [\"MIT\"]\n}"
        }
        val packagesSection = if (allRequires.isEmpty()) "[]" else "[\n        " + lockPackages + "\n        ]"
        fixture.file("composer.lock", "{\n  \"packages\": " + packagesSection + ",\n  \"packages-dev\": []\n}\n")
    }
}

fun ProjectFixture.pub(block: PubBuilder.() -> Unit) {
    PubBuilder(this).apply(block).build()
}

class PubBuilder(private val fixture: ProjectFixture) {
    private var name = "test_pub"
    private var version = "1.0.0"
    private var sdkConstraint = ">=2.12.0 <4.0.0"
    private val dependencies = mutableMapOf<String, String>()
    private val devDependencies = mutableMapOf<String, String>()
    fun name(name: String) { this.name = name }
    fun version(version: String) { this.version = version }
    fun sdkConstraint(constraint: String) { sdkConstraint = constraint }
    fun dependency(name: String, constraint: String = "any") { dependencies[name] = constraint }
    fun devDependency(name: String, constraint: String = "any") { devDependencies[name] = constraint }
    fun build() {
        val depsYaml = if (dependencies.isEmpty()) "" else "dependencies:\n" + dependencies.entries.joinToString("\n") { (k, v) -> "  " + k + ": " + v }
        val devDepsYaml = if (devDependencies.isEmpty()) "" else "dev_dependencies:\n" + devDependencies.entries.joinToString("\n") { (k, v) -> "  " + k + ": " + v }
        fixture.file("pubspec.yaml", "name: " + name + "\nversion: " + version + "\nenvironment:\n  sdk: \"" + sdkConstraint + "\"\n" + depsYaml + "\n" + devDepsYaml + "\n")
        val lockEntries = (dependencies + devDependencies).entries.joinToString("\n") { (k, v) ->
            val ver = if (v.trim() == "any" || v.trim().isBlank()) "1.0.0" else v.trim().trimStart('^', '~')
            "  " + k + ":\n    dependency: \"direct main\"\n    description:\n      name: " + k + "\n      sha256: \"abc123\"\n      url: \"https://pub.dev\"\n    source: hosted\n    version: \"" + ver + "\""
        }
        val lockContent = if (lockEntries.isBlank()) "packages: {}" else "packages:\n" + lockEntries
        fixture.file("pubspec.lock", lockContent)
    }
}

fun ProjectFixture.sbt(block: SbtBuilder.() -> Unit) {
    SbtBuilder(this).apply(block).build()
}

class SbtBuilder(private val fixture: ProjectFixture) {
    private var scalaVersion = "2.13.12"
    private var projectVersion = "0.1.0"
    private val libraryDependencies = mutableListOf<String>()
    fun scalaVersion(version: String) { scalaVersion = version }
    fun projectVersion(version: String) { projectVersion = version }
    fun libraryDependency(coordinates: String) { libraryDependencies += coordinates }
    fun build() {
        val depsBlock = if (libraryDependencies.isEmpty()) "" else libraryDependencies.joinToString("\n") { dep ->
            val parts = dep.split(":")
            if (parts.size == 3) "libraryDependencies += \"" + parts[0] + "\" % \"" + parts[1] + "\" % \"" + parts[2] + "\""
            else "libraryDependencies += \"" + dep + "\""
        }
        fixture.file("build.sbt", "ThisBuild / scalaVersion := \"" + scalaVersion + "\"\nThisBuild / version := \"" + projectVersion + "\"\nThisBuild / organization := \"dev.rnett.test\"\n\n" + depsBlock + "\n")
        fixture.file("project/build.properties", "sbt.version=1.9.9\n")
    }
}

fun ProjectFixture.stack(block: StackBuilder.() -> Unit) {
    StackBuilder(this).apply(block).build()
}

class StackBuilder(private val fixture: ProjectFixture) {
    private var resolver = "lts-21.25"
    private var packageName = "test-stack"
    private var packageVersion = "0.1.0.0"
    private val extraDeps = mutableListOf<String>()
    private val buildDepends = mutableListOf<String>()
    fun resolver(resolver: String) { this.resolver = resolver }
    fun packageName(name: String) { packageName = name }
    fun packageVersion(version: String) { packageVersion = version }
    fun extraDep(dep: String) { extraDeps += dep }
    fun buildDepends(dep: String) { buildDepends += dep }
    fun build() {
        val extraDepsYaml = if (extraDeps.isEmpty()) "" else "extra-deps:\n" + extraDeps.joinToString("\n") { "  - " + it }
        fixture.file("stack.yaml", "resolver: " + resolver + "\npackages:\n  - .\n" + extraDepsYaml + "\n")
        val depsField = if (buildDepends.isEmpty()) "  build-depends: base >= 4.7 && < 5" else "  build-depends: " + buildDepends.joinToString(", ")
        fixture.file(packageName + ".cabal", "cabal-version: 2.4\nname: " + packageName + "\nversion: " + packageVersion + "\nsynopsis: Test package\ncategory: Test\nauthor: Test\nmaintainer: test@test.com\nlicense: MIT\n\nlibrary\n  exposed-modules: Lib\n" + depsField + "\n  default-language: Haskell2010\n")
        fixture.file("src/Lib.hs", "module Lib where\nhello = \"world\"\n")
        fixture.file("Setup.hs", "import Distribution.Simple\nmain = defaultMain\n")
    }
}

fun ProjectFixture.bower(block: BowerBuilder.() -> Unit) {
    BowerBuilder(this).apply(block).build()
}

/** Writes a `bower.json`; ORT's Bower manager runs `bower install` and `bower list --json` itself. */
class BowerBuilder(private val fixture: ProjectFixture) {
    private var name = "test-bower"
    private val dependencies = mutableMapOf<String, String>()
    fun name(name: String) { this.name = name }
    fun dependency(name: String, version: String) { dependencies[name] = version }
    fun build() {
        val depsJson = dependencies.entries.joinToString(",\n    ") { (k, v) -> "\"" + k + "\": \"" + v + "\"" }
        fixture.file("bower.json", "{\n  \"name\": \"" + name + "\",\n  \"dependencies\": {\n    " + depsJson + "\n  }\n}\n")
    }
}

fun ProjectFixture.conan(block: ConanBuilder.() -> Unit) {
    ConanBuilder(this).apply(block).build()
}

/**
 * Writes a `conanfile.txt` plus a repo `.ort.yml` enabling `allow_dynamic_versions`: without it ORT's Conan manager
 * refuses a project that has no lockfile configured through its `lockfileName` option.
 */
class ConanBuilder(private val fixture: ProjectFixture) {
    private val requires = mutableListOf<String>()
    fun require(reference: String) { requires += reference }
    fun build() {
        fixture.file("conanfile.txt", "[requires]\n" + requires.joinToString("\n") + "\n")
        fixture.file(".ort.yml", "analyzer:\n  allow_dynamic_versions: true\n")
    }
}

fun ProjectFixture.gleam(block: GleamBuilder.() -> Unit) {
    GleamBuilder(this).apply(block).build()
}

/**
 * Writes `gleam.toml` and its `manifest.toml` lockfile. With the lockfile present ORT's Gleam manager needs no
 * `gleam` CLI: it reads the manifest and queries the Hex API. [hexPackage]'s checksum must be the real outer
 * checksum of the Hex tarball, because ORT verifies the downloaded source artifact against it.
 */
class GleamBuilder(private val fixture: ProjectFixture) {
    private var name = "test_gleam"
    private var version = "1.0.0"
    private val packages = mutableListOf<Triple<String, String, String>>()
    fun name(name: String) { this.name = name }
    fun hexPackage(name: String, version: String, outerChecksum: String) { packages += Triple(name, version, outerChecksum) }
    fun build() {
        val deps = packages.joinToString("\n") { (n, v, _) -> n + " = \"== " + v + "\"" }
        fixture.file("gleam.toml", "name = \"" + name + "\"\nversion = \"" + version + "\"\n\n[dependencies]\n" + deps + "\n")
        val manifestPackages = packages.joinToString("\n") { (n, v, c) ->
            "  { name = \"" + n + "\", version = \"" + v + "\", build_tools = [\"gleam\"], requirements = [], otp_app = \"" + n + "\", source = \"hex\", outer_checksum = \"" + c.uppercase() + "\" },"
        }
        val requirements = packages.joinToString("\n") { (n, v, _) -> n + " = { version = \"== " + v + "\" }" }
        fixture.file("manifest.toml", "packages = [\n" + manifestPackages + "\n]\n\n[requirements]\n" + requirements + "\n")
    }
}

suspend fun ProjectFixture.bareGitFixture(
    url: String = "https://github.com/oss-review-toolkit/ort.git",
    revision: String = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2"
): ProjectFixture = withContext(Dispatchers.IO) {
    require(revision.length == 40) { "bareGitFixture revision must be a pinned 40-char SHA, got " + revision.length + " chars" }
    root.createDirectories()
    runGit(root, "init")
    runGit(root, "config", "user.email", "test@test.com")
    runGit(root, "config", "user.name", "Test")
    // A throwaway fixture commit must not invoke the developer's signing setup, which can hang or prompt.
    runGit(root, "config", "commit.gpgsign", "false")
    file("README.md", "# bare-git fixture\n")
    file(".gitignore", "")
    // Provide a supported managed file inside the git repo so DependencyAnalyzer.findProjectManagedFiles
    // (which filters out Unmanaged) finds a project. Use Gradle (already used by passing tests) to
    // avoid npm lockfile generation. This keeps the repo as a git repo (.git present) while giving
    // ORT a real project to analyze; download goes through normal pipeline and VcsBlacklist removes .git.
    file("settings.gradle", "rootProject.name = 'bare-git-fixture'")
    file("build.gradle", "plugins { id 'java' }\nrepositories { mavenCentral() }\ndependencies { implementation 'org.slf4j:slf4j-api:1.7.32' }\n")
    runGit(root, "add", ".")
    runGit(root, "commit", "-m", "initial", "--author=Test <test@test.com>")
    this@bareGitFixture
}

private suspend fun runGit(dir: java.nio.file.Path, vararg args: String) = withContext(Dispatchers.IO) {
    val process = ProcessBuilder(listOf("git") + args.toList())
        .directory(dir.toFile())
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    try {
        val finished = process.waitFor(30, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            process.waitFor()
            throw IllegalStateException("Timed out running 'git ${args.joinToString(" ")}' in $dir.")
        }
        check(process.exitValue() == 0) {
            "git ${args.joinToString(" ")} failed with exit code ${process.exitValue()} in $dir."
        }
    } catch (e: CancellationException) {
        process.destroyForcibly()
        throw e
    } catch (e: Exception) {
        try {
            process.destroyForcibly()
        } catch (_: Exception) {}
        throw e
    }
}
