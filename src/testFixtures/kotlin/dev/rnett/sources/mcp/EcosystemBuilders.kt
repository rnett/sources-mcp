package dev.rnett.sources.mcp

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