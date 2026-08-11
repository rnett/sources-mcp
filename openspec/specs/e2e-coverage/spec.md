# E2E Coverage Spec

## Purpose

Defines the supported E2E ecosystem matrix and the CI toolchain-availability contract for verifying full-path resolution (detect → download → CAS-normalize) across all promoted ecosystems.

## Requirements

### Requirement: Supported E2E Ecosystem Matrix

The system SHALL maintain an authoritative matrix of E2E resolution support levels: Full E2E, Analysis-Only, Deferred-Blocked, Deferred-macOS, and Deferred-later-easy. The taxonomy SHALL be: Full E2E — baseline Gradle, Maven, NPM, Cargo plus the add-now Go, Bundler, Composer, Pub, SBT, and Stack once their full-path integration tests land; Analysis-Only — Python/PIP (existing analysis-only integration test; full download+CAS promotion blocked until `self-contained-tool-provisioning` / ORT #12279); Deferred-Blocked — NuGet, Mix, ReBar3, Bazel (no coverage claim; require helper binaries via `self-contained-tool-provisioning`); Deferred-macOS — Carthage, CocoaPods, SwiftPM; Deferred-later-easy — Bower (overlaps the NPM/JS toolchain), Conan (download support experimental), Gleam (download support unknown). The matrix SHALL NOT claim "all ecosystems except Unmanaged". Promoting an ecosystem to "Full E2E" SHALL require successful detect → download → CAS-normalize integration tests.

#### Scenario: Full E2E promotion

- **WHEN** an ecosystem is promoted to Full E2E (e.g., Go, Bundler, Composer, Pub, SBT, Stack)
- **THEN** it SHALL have integration coverage for the complete resolution path and assert correct CAS normalization.

#### Scenario: Python remains Analysis-Only

- **WHEN** the supported-e2e matrix is consulted for Python/PIP
- **THEN** it SHALL be listed as Analysis-Only with its existing analysis-only integration test
- **AND** it SHALL NOT be claimed as Full E2E until promotion is unblocked by `self-contained-tool-provisioning` / ORT #12279

#### Scenario: Deferred-Blocked ecosystems carry no coverage claim

- **WHEN** the supported-e2e matrix is consulted for NuGet, Mix, ReBar3, or Bazel
- **THEN** they SHALL be listed as Deferred-Blocked pending helper binaries via `self-contained-tool-provisioning`
- **AND** they SHALL NOT claim analysis-only or full e2e coverage

#### Scenario: Deferred-later-easy ecosystems

- **WHEN** the supported-e2e matrix is consulted for Bower, Conan, or Gleam
- **THEN** they SHALL be listed as Deferred-later-easy with their rationale: Bower overlaps the NPM/JS toolchain (low incremental value); Conan download support is experimental (analysis-first later); Gleam download support is unknown (spike later)

### Requirement: CI Toolchain Availability Contract

The CI pipeline SHALL provision required toolchains (Go, Ruby, PHP, Dart, SBT, Stack) and SHALL fail via a version-smoke gate if any required binary is absent, preventing silent test skips due to environment drift.

#### Scenario: CI version-smoke gate fails

- **WHEN** a required toolchain binary is missing on the CI runner
- **THEN** the CI job SHALL fail at the version-smoke step before running tests.
