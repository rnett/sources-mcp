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

The suite SHALL maintain passing analyzer-level integration coverage for: Gradle (single, Kotlin JVM, KMP with explicit `kotlin{}` targets, multi-module via root `settings.gradle` + `include(":module")`), NPM (single project and workspaces), Maven (single and multi-module), Cargo (`Cargo.toml` + `Cargo.lock` + target file `src/lib.rs` or `src/main.rs`), Go, Bundler, Composer, Pub, SBT, and Stack.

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

#### Scenario: Full path resolution for promoted ecosystems

- **WHEN** toolchains for Go, Bundler, Composer, Pub, SBT, or Stack are available
- **THEN** analysis SHALL succeed and assert correct CAS normalization for their respective dependencies.

### Requirement: External Toolchain Gating

Tests requiring external toolchains (go, bundle, composer, dart, sbt, stack, python-inspector) SHALL gate on JUnit 5 assumptions keyed to a toolchain probe; they SHALL be reported as skipped (never failed) when the probe reports absent, and SHALL assert successful analysis when present — they MUST NOT assert failure as the expected outcome of a missing toolchain. The probe SHALL bound any subprocess with a timed `waitFor` and `destroyForcibly()` on timeout and SHALL return `false` on any error, timeout, or non-zero exit. The gating mechanism SHALL have environment-independent unit coverage (a probe for a nonexistent binary returns `false`).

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

### Requirement: Structural Fixture Coverage

The integration suite SHALL include structural fixtures that exercise multi-project and multi-target isolation through the real analyzer.

#### Scenario: Multi-module Gradle isolation (S1)

- **WHEN** a fixture provides a root `settings.gradle` with `include(":module")` and a subdirectory module
- **THEN** analysis SHALL detect both the root and module projects, resolve dependencies for each, and keep project paths isolated

#### Scenario: NPM workspace isolation (S2)

- **WHEN** an NPM workspace fixture provides a root workspace `package.json` and two sub-packages, each with its own `package-lock.json` (an empty `{}` lockfile is acceptable for ORT to detect the sub-package as an individual project)
- **THEN** analysis SHALL detect each sub-package as an individual NPM project and keep per-package dependency results isolated

#### Scenario: Real KMP project (S3)

- **WHEN** a fixture configures a REAL Kotlin Multiplatform project via `kotlin { jvm(); js(IR) { browser() }; wasmWasi { nodejs() } }` (or a minimal target set)
- **THEN** analysis SHALL assert multi-target dependency visibility through the real analyzer, replacing mock-only KMP coverage

### Requirement: Protocol, Configuration & Safety E2E Coverage

The integration suite SHALL include end-to-end coverage for MCP protocol output, ORT configuration discovery, and safety invariants.

#### Scenario: show_active_config protocol output (P1)

- **WHEN** the `show_active_config` MCP tool is exercised end-to-end through the protocol
- **THEN** it SHALL return structured output with stable fields

#### Scenario: ORT configuration discovery (P2)

- **WHEN** a fixture provides an `.ort.yml` and/or sets `ORT_CONFIG_DIR`
- **THEN** sync/analyze SHALL observe the provided ORT configuration

#### Scenario: Secret redaction (P3)

- **WHEN** a sync/analyze flow encounters secret-like values
- **THEN** the MCP response SHALL redact them
- **AND** raw secrets SHALL never appear in MCP response text

#### Scenario: Manifest deserialization safety through a real flow (P4)

- **WHEN** a `manifest.json` or similar on-disk artifact is deserialized through the REAL sync/check flow and contains a UNC path, an overlong path, or a non-absolute-local path
- **THEN** the value SHALL be rejected
- **AND** error output SHALL contain NO client-visible absolute filesystem paths

### Requirement: Resolution Semantics & Limits Coverage

The integration suite SHALL include tests that assert resolution semantics and the enforcement of documented limits.

#### Scenario: Supplementary build-dependencies (R1)

- **WHEN** a Gradle project declares plugins or a Maven project declares extensions
- **THEN** they SHALL appear under the build-dependency reporting path

#### Scenario: Transitive vs direct classification (R2)

- **WHEN** a resolved project contains both direct and transitive dependencies
- **THEN** the results SHALL distinguish direct from transitive classification

#### Scenario: Input truncation at the documented limit (R3)

- **WHEN** a project has more than `MAX_RENDERED_DEPENDENCIES` (= 200) dependencies
- **THEN** rendering SHALL truncate at the 200/201 boundary with an explicit truncation marker rather than silently dumping the full list

#### Scenario: Download parallelism enforcement (R4)

- **WHEN** a batch download exceeds the configured parallelism limit
- **THEN** the maximum number of concurrent in-flight downloads SHALL never exceed the configured limit, proven by an integration test at the downloader service boundary with controllable slow I/O (unit-only coverage is insufficient)