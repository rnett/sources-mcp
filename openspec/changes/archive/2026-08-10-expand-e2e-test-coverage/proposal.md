# Proposal: Expand E2E test coverage and provision CI toolchains

## Why

ORT 92.0.0 resolves 29 active package managers, but e2e coverage (detect → download → CAS-normalize) is currently limited to a baseline of Gradle, Maven, NPM, and Cargo. Other ecosystems either have analysis-only coverage or are deferred due to missing host toolchains. Provisioning these toolchains on CI is required to promote ecosystems like Go, Bundler, Composer, Pub, SBT, and Stack to full e2e support and to prevent "everything skipped" bitrot in the integration test suite.

## What Changes

- **Ecosystem E2E Expansion**: Promote Go from analysis-only to full e2e, and add full e2e support for Bundler (Ruby), Composer (PHP), Pub (Dart), SBT (Scala), and Stack (Haskell). The e2e test suites themselves are phased and deferred (Phases 1–7).
- **Structural Fixtures**: Add standardized fixtures for multi-module Gradle projects, NPM workspaces/monorepos, and real Kotlin Multiplatform (KMP) projects to replace mock-only coverage.
- **CI Toolchain Provisioning (implemented immediately)**: CI (`ci.yaml`) already installs the required toolchains (Go, Ruby, PHP, Dart, SBT, Stack) on `ubuntu-latest` and runs a version-smoke gate that fails if required binaries are missing. This provisioning is part of this change's CI slice, implemented NOW rather than as a deferred task.
- **Protocol & Safety E2E**: Add e2e tests for the `show_active_config` tool, ORT config discovery (`.ort.yml`), secret redaction, and manifest deserialization safety.
- **Resolution Semantics & Limits**: Assert resolution of supplementary build-dependencies, transitive vs direct classification, and enforcement of download parallelism and input truncation limits.

## Scope

- **In scope**: E2E expansion for Go, Bundler, Composer, Pub, SBT, Stack; structural fixtures (S1-S3); CI toolchain provisioning (Phase 0, implemented immediately); protocol/safety e2e (P1-P4); resolution semantics/limits (R1-R4); `e2e-coverage` and `test-harness` spec deltas.
- **Out of scope**: Deferred-Blocked ecosystems (NuGet, Mix, ReBar3, Bazel) and full promotion of Python/PIP (which stays Analysis-Only with its existing analysis-only test) until unblocked by `self-contained-tool-provisioning`; deferred-later-easy ecosystems (Bower, Conan, Gleam); macOS-oriented ecosystems (Carthage, CocoaPods, SwiftPM); changing PM selection policy.

## Non-Goals

- No implementation of the e2e test suites within this proposal's OpenSpec artifacts (materialization only) — the test-writing phases are phased/deferred work. The CI toolchain provisioning (Phase 0) is implemented immediately as this change's CI slice (`.github/workflows/ci.yaml`), not as an OpenSpec task.
- No unblocking of ORT `ProcessCapture` / `self-contained-tool-provisioning` seams.
- No macOS runners or multi-OS matrix expansion.

## Capabilities

### New Capabilities
- `e2e-coverage`: Documented supported-e2e ecosystem matrix, coverage claims, and CI toolchain-availability contract.

### Modified Capabilities
- `test-harness`: Expanded multi-ecosystem analysis coverage requirements and toolchain-gated skip semantics (via `Assumptions.assumeTrue`).

## Impact

CI toolchain provisioning (Phase 0) is implemented immediately in `.github/workflows/ci.yaml`: the `check` job installs the additional toolchains (increasing cold-start time) and the version-smoke gate fails CI if any required binary is missing, ensuring add-now ecosystems are actually tested rather than silently skipped. The e2e test suites that consume these toolchains are phased and deferred (Phases 1–7). Integration tests will provide higher confidence in full-path resolution and CAS normalization across a wider ecosystem matrix. Existing `TestToolchains` helpers already cover Go, Composer, and Dart; only the missing probes (Bundler, SBT, Stack) and the new fixture generators will be added in Phase 1.
