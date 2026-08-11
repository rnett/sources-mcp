# Design: Expand E2E test coverage and provision CI toolchains

## Context

ORT 92.0.0 resolves 29 package managers, but full-path E2E coverage (detect → download → CAS-normalize) is currently verified only for a subset (Gradle, Maven, NPM, Cargo). This change promotes Go to full E2E and adds five new ecosystems: Bundler, Composer, Pub, SBT, and Stack. These "add-now" ecosystems require host toolchains which are provisioned on CI via GitHub Actions (Phase 0, implemented immediately in `.github/workflows/ci.yaml`).

**Dependency relationship (not a hard gate):** The add-now work in this change (Phases 1–7: Go/Bundler/Composer/Pub/SBT/Stack full-path plus S/P/R structural, protocol, and semantics coverage) proceeds NOW and is NOT gated on `self-contained-tool-provisioning`; this change records no hard `depends_on` on that blocked change. The dependency applies only to the LATER promotion of the DEFER-BLOCKED ecosystems (Python/PIP full download+CAS; NuGet, Mix, ReBar3, Bazel), which require helper binaries provided by `self-contained-tool-provisioning` (blocked on ORT #12279); that relationship is captured as a Phase 7 backlog item.

## Goals / Non-Goals

**Goals:**
- Expand the E2E support matrix to include Go, Bundler, Composer, Pub, SBT, and Stack.
- Provision CI toolchains on `ubuntu-latest` for promoted ecosystems (implemented immediately).
- Implement structural fixtures for multi-module, monorepo, and KMP projects.
- Verify resolution semantics (limits, redaction, parallelism).
- Maintain a version-smoke gate on CI to prevent silent skips.

**Non-Goals:**
- Do not unblock or implement `self-contained-tool-provisioning` seams.
- No support for macOS runners, deferred-blocked toolchains (NuGet, Mix, ReBar3, Bazel), or full promotion of Python/PIP (stays Analysis-Only).
- No changes to production package manager selection logic.

## Ecosystem Support Matrix

| Ecosystem | Level | Toolchain | CI Provisioning |
|---|---|---|---|
| Gradle, Maven, NPM, Cargo | Full E2E (baseline) | Baseline | (Existing) |
| Go | Full E2E | `go` | `setup-go` |
| Bundler (Ruby) | Full E2E | `bundle` | `setup-ruby` |
| Composer (PHP) | Full E2E | `composer` | `setup-php` |
| Pub (Dart) | Full E2E | `dart` | `setup-dart` |
| SBT (Scala) | Full E2E | `sbt` | `setup-sbt` |
| Stack (Haskell) | Full E2E | `stack` | `setup-stack` |
| Python/PIP | Analysis-Only | `python-inspector` (Blocked) | Deferred |
| NuGet, Mix/Elixir, ReBar3/Erlang, Bazel | Deferred-Blocked | Tool-Provisioner (Blocked) | Deferred |
| Carthage, CocoaPods, SwiftPM | Deferred-macOS | macOS-only | N/A |
| Bower | Deferred-later-easy | N/A | N/A |
| Conan | Deferred-later-easy | N/A | N/A |
| Gleam | Deferred-later-easy | N/A | N/A |

**Coverage-level taxonomy (source of truth — do NOT claim "all ecosystems except Unmanaged"):**
- **Full E2E**: detect → download → CAS-normalize verified by integration tests — baseline (Gradle, Maven, NPM, Cargo) plus the add-now ecosystems (Go, Bundler, Composer, Pub, SBT, Stack) once their full-path tests land (Phases 2–3).
- **Analysis-Only**: Python/PIP — HAS an existing analysis-only integration test; full download+CAS promotion is BLOCKED until `self-contained-tool-provisioning` / ORT #12279.
- **Deferred-Blocked**: NuGet, Mix, ReBar3, Bazel — NO integration coverage of any kind; they need helper binaries (nuget-inspector, mix_sbom, bombom, buildozer) via `self-contained-tool-provisioning`; no analysis-only claim.
- **Deferred-macOS**: Carthage, CocoaPods, SwiftPM — macOS-oriented; not on `ubuntu-latest` now.
- **Deferred-later-easy**: Bower (overlaps the NPM/JS toolchain — low incremental value), Conan (download support experimental — analysis-first later), Gleam (download support unknown — spike later).

## CI Toolchain Provisioning (Phase 0 — IMPLEMENTED NOW)

Toolchains are added to the `check` job in `.github/workflows/ci.yaml` using standard GitHub Actions:
- `actions/setup-go`
- `ruby/setup-ruby`
- `shivammathur/setup-php` (tools: composer)
- `dart-lang/setup-dart`
- `sbt/setup-sbt`
- `haskell-actions/setup`

A **version-smoke step** runs after setup to verify binary availability (e.g., `go version`, `bundle --version`). If any promoted tool is missing, the CI job fails immediately. This provisioning is implemented immediately as this change's CI slice (`.github/workflows/ci.yaml`) and is complete; the test-writing phases are the remaining work. Blocked helper binaries (python-inspector, nuget-inspector, mix_sbom, bombom, buildozer) are NOT installed on the CI PATH by default.

## Test Catalog Design

### Ecosystem Full-Path Tests (E1-E6)
Integration tests utilizing `ProjectFixture` to scaffold minimal lockfiles. Tests gate on `TestToolchains` availability probes (`assumeTrue`) but are expected to pass on CI. Asserts include:
- Successful analysis.
- Dependency downloading.
- CAS normalization (content hashes, structure).

### Structural Fixtures (S1-S3)
- **S1 Multi-module Gradle**: Root `settings.gradle` with `include(":module")` + subdir module; assert both projects detected, download from root and module, and project-path isolation.
- **S2 NPM Workspaces**: Root workspace `package.json` + 2 sub-packages, each with its own `package-lock.json` (an empty `{}` lockfile is acceptable for ORT to detect it as an individual project); assert per-package isolation.
- **S3 KMP**: REAL `kotlin{}` targets (jvm, js(IR){browser()}, wasmWasi{nodejs()} or a minimal target set); assert multi-target dependency visibility via the real analyzer, replacing mock-only KMP coverage.

### Protocol, Config & Safety (P1-P4)
- **P1 `show_active_config`**: MCP tool protocol e2e — structured output, stable fields.
- **P2 ORT Config**: `.ort.yml` and `ORT_CONFIG_DIR` observed by sync/analyze.
- **P3 Secret Redaction**: Secret-like values redacted; raw secrets never in MCP response text.
- **P4 Manifest Safety**: Reject UNC, overlong, or non-absolute-local paths in `manifest.json` through the REAL sync/check flow; assert error output contains NO client-visible absolute filesystem paths.

### Resolution Semantics & Limits (R1-R4)
- **R1 Build-deps**: Gradle plugins/Maven extensions appear under the build-dependency reporting path.
- **R2 Transitive Classification**: Assert direct vs transitive classification.
- **R3 Truncation**: `MAX_RENDERED_DEPENDENCIES = 200` boundary — truncation marker at 200/201, not a silent full dump.
- **R4 Parallelism**: Enforcement of download limits (max in-flight ≤ configured limit) via integration test at the downloader service boundary with controllable slow I/O (unit-only is insufficient).

## Risks & Mitigations

- **CI Time**: Measure after Phase 2; target < 10 min cold.
- **Flakiness**: Minimal fixtures, aggressive timeouts, and phased rollout.
- **Bitrot**: Version-smoke gate on CI prevents environment-induced skips.
- **Overclaim**: The coverage-level taxonomy above is the source of truth; never claim "all ecosystems except Unmanaged".

## Open Questions

- **Q1**: PR-blocking vs optional job for toolchain-heavy e2e? (Default: keep on required `check` job).
- **Q2**: Ecosystem spread aggressiveness? (Default: add-now = 6 ecosystems).
- **Q3**: Pre-install blocked ORT helpers on CI? (Default: No, wait for `self-contained-tool-provisioning`).
- **Q4**: Soft CI time budget? (Default: revisit if cold `check` > 10 min).
