## Implementation Sequence

The tasks are grouped into phases. Each phase must be verified before proceeding to the next.

> Sequencing: Phase 0 (CI toolchain provisioning) was implemented immediately as part of this change's CI slice (`.github/workflows/ci.yaml`) and is marked complete below; the test-writing phases (1–7) remain unchecked and are this change's deferred work. The add-now work (Phases 1–7: Go/Bundler/Composer/Pub/SBT/Stack full-path plus structural/protocol/semantics coverage) is NOT gated on `self-contained-tool-provisioning`; that dependency applies only to the later promotion of the DEFER-BLOCKED ecosystems.

## 0. CI Toolchain Provisioning (IMPLEMENTED NOW — complete)

- [x] 0.1 Update `.github/workflows/ci.yaml` to include toolchain setup for `ubuntu-latest`: `setup-go`, `setup-ruby`, `setup-php`, `setup-dart`, `setup-sbt`, `haskell-actions/setup`.
- [x] 0.2 Add a version-smoke gate step to CI that executes `<tool> --version` for all newly added toolchains; verify CI fails if a tool is missing.

> Phase 0 is DONE: the CI toolchain setup steps and version-smoke gate were implemented immediately in this change's CI slice (file: `.github/workflows/ci.yaml`) and are verified green on GHA. Completing/archiving this change must NOT re-implement the CI provisioning; only the test-writing phases below remain as unchecked work.

## 1. Test Harness Extensions

- [ ] 1.1 Add `TestToolchains` availability probes for the missing toolchains: Bundler (`bundle`/Ruby), SBT, and Stack. Go, Composer, and Dart probes already exist and must not be re-added.
- [ ] 1.2 Update `ProjectFixture` DSL to support generators for Bundler (Gemfile), Composer (composer.json), Pub (pubspec.yaml), SBT (build.sbt), and Stack (stack.yaml). The existing Go builder (which already generates `go.mod` + `go.sum`) is unchanged.
- [ ] 1.3 Implement timed `waitFor` + `destroyForcibly()` + `Dispatchers.IO` in the new `ProjectFixture` generators that invoke external tools (#18/#21).
- [ ] 1.4 Create a shared "full path" assertion helper for verifying analysis → download → CAS-normalization.

## 2. Promote Go and Initial Ecosystems

- [ ] 2.1 Promote Go to Full E2E (E1): extend beyond `testGoAnalysis` with the full path (download + CAS normalization) using the existing Go fixture builder (which already generates `go.mod` + `go.sum`); gate on `go`.
- [ ] 2.2 Implement Full E2E tests for Pub (E4) and Composer (E3).
- [ ] 2.3 Verify CI toolchain-smoke step passes on GHA and tests show 0 unexpected skips.

## 3. Remaining Add-Now Ecosystems

- [ ] 3.1 Implement Full E2E tests for Bundler (E2), SBT (E5), and Stack (E6).
- [ ] 3.2 Record and analyze CI timings for the expanded e2e suite.

## 4. Structural Fixtures

- [ ] 4.1 Implement Multi-module Gradle fixture (S1): root `settings.gradle` with `include(":module")` + subdir module; assert both projects detected, download from root and module, and project-path isolation.
- [ ] 4.2 Implement NPM Workspaces fixture (S2): root workspace `package.json` + 2 sub-packages, each with its own `package-lock.json` (an empty `{}` lockfile is acceptable for ORT to detect it as an individual project); assert per-package isolation.
- [ ] 4.3 Implement REAL KMP project fixture (S3): configure `kotlin{}` with `jvm()`, `js()`, and `wasmWasi()`; assert multi-target dependency visibility.

## 5. Protocol, Config & Safety

- [ ] 5.1 Implement E2E test for `show_active_config` MCP tool protocol (P1).
- [ ] 5.2 Implement e2e test for ORT config discovery (P2): verify `.ort.yml` and `ORT_CONFIG_DIR` are observed by sync/analyze.
- [ ] 5.3 Implement Secret Redaction e2e test (P3): assert secret-like values are redacted and raw secrets never appear in MCP response text.
- [ ] 5.4 Implement Manifest Deserialization Safety test (P4): verify UNC, overlong, and non-absolute-local paths are rejected by the REAL sync/check flow (#17), and assert error output contains NO client-visible absolute filesystem paths (#24).

## 6. Resolution Semantics & Limits

- [ ] 6.1 Assert resolution of supplementary build-dependencies (R1) for Gradle and Maven.
- [ ] 6.2 Assert direct vs transitive classification (R2).
- [ ] 6.3 Verify input truncation at `MAX_RENDERED_DEPENDENCIES = 200` boundary (R3).
- [ ] 6.4 Implement download parallelism enforcement test (R4): prove max in-flight ≤ configured limit at the downloader service boundary (#14/#20).

## 7. Spec Hygiene & Backlog

- [ ] 7.1 Update `docs/tools/*.md` and run `./gradlew :updateToolsList` if tool metadata changes.
- [ ] 7.2 Document the final supported-e2e ecosystem matrix (Full E2E / Analysis-Only / Deferred-Blocked / Deferred-macOS / Deferred-later-easy) and skip/blocked semantics in project documentation.
- [ ] 7.3 Capture backlog for DEFER-BLOCKED ecosystems (NuGet, Mix, ReBar3, Bazel — gated on `self-contained-tool-provisioning` / ORT #12279), deferred-macOS ecosystems (Carthage, CocoaPods, SwiftPM), and deferred-later-easy ecosystems (Bower — overlaps the NPM/JS toolchain, low incremental value; Conan — download support experimental, analysis-first later; Gleam — download support unknown, spike later).
- [ ] 7.4 Run `openspec validate expand-e2e-test-coverage` and ensure all integration tests pass.
