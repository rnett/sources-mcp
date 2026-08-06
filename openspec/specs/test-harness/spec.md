# Test Harness Spec

## Purpose

TBD

## Requirements

### Requirement: Test Harness Fixture

The system SHALL provide a `ProjectFixture` DSL that allows tests to scaffold temporary project directories with required manifest files (e.g., `build.gradle`, `package.json`, `pom.xml`, `Cargo.toml`, `go.mod`). The `ProjectFixture` DSL SHALL live in the testFixtures source set and SHALL be consumable from both the test and integrationTest suites without duplication. The NPM builder SHALL write a `package-lock.json` for every scaffolded package (root and sub-packages) unless a test explicitly opts out via `skipLockFile()`.

#### Scenario: Setup Kotlin JVM Project

- **WHEN** a test requests a Kotlin JVM project via `kotlinJvm { addDependency(...) }`
- **THEN** the fixture creates a `build.gradle` with the `org.jetbrains.kotlin.jvm` plugin and the specified dependencies

#### Scenario: Setup Kotlin Multiplatform Project

- **WHEN** a test requests a KMP project with specific targets (e.g., `jvm()`, `js()`, `wasmWasi()`)
- **THEN** the fixture configures a `build.gradle` applying `org.jetbrains.kotlin.multiplatform` and correctly structures the `commonMain` dependencies

#### Scenario: Setup Multi-Module Gradle Project

- **WHEN** a test adds submodules via `addModule(name, script)`
- **THEN** the fixture creates a root `settings.gradle` including the modules and writes the respective `build.gradle` files in subdirectories

#### Scenario: Setup NPM Workspaces

- **WHEN** a test configures NPM workspaces
- **THEN** the fixture creates the root `package.json` and sub-package `package.json` files, ensuring that `package-lock.json` is generated for each to satisfy ORT's detection requirements

### Requirement: Multi-Ecosystem Analysis Coverage

The suite SHALL maintain passing analyzer-level integration coverage for: Gradle (single, Kotlin JVM, KMP with explicit `kotlin{}` targets, multi-module via root `settings.gradle` + `include(":module")`), NPM (single project and workspaces), Maven (single and multi-module), and Cargo (`Cargo.toml` + `Cargo.lock` + target file `src/lib.rs` or `src/main.rs`).

#### Scenario: NPM workspaces with per-sub-package lockfiles

- **WHEN** an NPM workspace fixture provides a `package-lock.json` per sub-package
- **THEN** analysis SHALL succeed and each sub-package SHALL be detected as an individual NPM project

#### Scenario: NPM workspaces without a sub-package lockfile

- **WHEN** any sub-package omits its lockfile
- **THEN** analysis SHALL fail with `ProjectAnalysisFailedException` (negative requirement)

#### Scenario: Go analysis passes when the toolchain is available

- **WHEN** the Go toolchain is available
- **THEN** the Go fixture test SHALL pass and assert ORT reports the Go project with the declared dependency resolved

#### Scenario: Pip analysis passes when python-inspector is available

- **WHEN** python-inspector is available
- **THEN** the Pip fixture test SHALL pass and assert ORT reports the Pip project with the pinned requirement resolved

### Requirement: External Toolchain Gating

Tests requiring external toolchains (go binary, python-inspector) SHALL gate on JUnit 5 assumptions keyed to a toolchain probe; they SHALL be reported as skipped (never failed) when the probe reports absent, and SHALL assert successful analysis when present — they MUST NOT assert failure as the expected outcome of a missing toolchain. The probe SHALL bound any subprocess with a timed `waitFor` and `destroyForcibly()` on timeout and SHALL return `false` on any error, timeout, or non-zero exit. The gating mechanism SHALL have environment-independent unit coverage (a probe for a nonexistent binary returns `false`).

#### Scenario: Gated test is skipped when the toolchain is absent

- **WHEN** a toolchain probe reports the external toolchain absent
- **THEN** the test is reported as skipped (JUnit 5 assumption), never failed

#### Scenario: Gated test asserts success when the toolchain is present

- **WHEN** a toolchain probe reports the external toolchain present
- **THEN** the test runs and asserts successful analysis — it MUST NOT assert failure as the expected outcome

#### Scenario: Probe subprocesses are bounded

- **WHEN** a probe runs the external tool via `ProcessBuilder`
- **THEN** it uses a timed `waitFor(timeout, unit)` with `destroyForcibly()` on timeout and returns `false` on any error, timeout, or non-zero exit

#### Scenario: Probe is environment-independent

- **WHEN** the probe mechanism is unit-tested with a guaranteed-absent binary
- **THEN** the probe returns `false` regardless of the environment