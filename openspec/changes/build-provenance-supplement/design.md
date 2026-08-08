# Design: Build Provenance Supplement

## Context

The project currently captures primary dependencies via ORT. However, build-time components (Gradle plugins, Maven extensions) are excluded. These are critical for security and provenance but often reside in different configurations (`buildscript` in Gradle, `.mvn/extensions.xml` in Maven).

Phase 1 focuses on "direct-artifact a-priori" discovery to avoid the complexity of full transitive resolution without impacting ORT core. Phase 2 will move this into ORT via a dedicated PR.

This change depends on `dependency-analysis-foundations` (the unblocked change owning the `AnalyzerConfiguration`/`RepositoryConfiguration` passthrough, which restores the caller's configuration to `findManagedFiles`/`analyze`, the `DependencyRequestOptions` parameter data class, and secure-by-default setup.py analysis) for its dependency-analysis options/config plumbing. It is decoupled from the `self-contained-tool-provisioning` (blocked tool-provisioning) feature — `depends_on: [dependency-analysis-foundations]`, not on that blocked change, so Phase 1 is not gated on it. The supplementary services MUST NOT diverge from the shared plumbing at `DependencyAnalyzer.kt:164-168` (the analyzer must keep translating the caller's options and reuse the single shared scan). Both changes modify the `dependency-analysis` spec and the `ViewManifest`/`DependencyAnalyzer` surfaces; their specs and validation must be reconciled before either is synced/archived.

## Goals

- Capture direct build-time artifacts.
- Isolate these from primary dependencies via synthetic scopes.
- Ensure I/O safety and performance (bounded concurrency, timeout).
- Maintain the `findManagedFiles()` single-scan invariant.
- Sequence correctly against the `dependency-analysis-foundations` change to avoid parallel divergence.

## Technical Architecture

### 1. Discovery Services

Two new services will be introduced to bridge the gap between the analyzer and the build-system specifics:

- **`GradlePluginSupplementService`**:
    - Scans `plugins { ... }` and `buildscript.classpath` configurations.
    - Extracts direct artifact coordinates.
    - Maps them to the `build:gradlePlugins` synthetic scope.
- **`MavenBuildPluginService`**:
    - Parses `.mvn/extensions.xml` and `<build><plugins>` in `pom.xml`.
    - Extracts coordinates for build extensions and plugins.
    - Maps them to the `build:mavenExtensions` synthetic scope.

Both services consume the existing managed-file set from the single `findManagedFiles()` scan; they MUST NOT invoke `findManagedFiles()` themselves (Single-Scan Invariant #29).

### 2. Integration with Analysis Pipeline

The `includeBuildProvenance` flag is owned by `DependencyRequestOptions` (NOT by `AnalyzerConfiguration`).

`AnalyzerConfiguration` is ORT-owned (`org.ossreviewtoolkit.model.config.AnalyzerConfiguration` from `ort` 92.0.0, `gradle/libs.versions.toml:32`); it cannot carry a project-specific `includeBuildProvenance` field. Instead, `DependencyRequestOptions.includeBuildProvenance: Boolean` (default `false`) is added, and `DependencyAnalyzer` translates it via `withPackageManagerOption` or internal branching when invoking ORT (never by editing the ORT model). When `true`:

1. The primary analysis runs as usual.
2. The supplementary services are invoked.
3. Supplementary artifacts are merged into the session view, tagged `isSupplementary = true` and mapped to the reserved synthetic scopes.

### 3. Manifest and Tagging

The `ViewManifest` is updated so that a `ViewDependency` carries an `isSupplementary: Boolean` (default `false`), and the `ViewManifest` records whether the view contains supplementary entries (e.g. `hasSupplementary`). This allows future UI or tools to distinguish between a project dependency and a build-tool dependency.

### 4. Synthetic Scopes

Scopes are anchored by the canonical `build:` prefix: `build:gradlePlugins` and `build:mavenExtensions`. The system treats these as internal, isolated scopes. Scope matching for synthetic scopes is **exact** (case-sensitive, full scope name) — this is a documented deviation from the user-scope suffix rule (`depScope.endsWith(":$userScope")`) and is transparent per Invariant #32 (mirroring the existing "Suffix scope matching is transparent" note in `openspec/specs/dependency-analysis/spec.md`). Synthetic scopes are NOT subject to user scope filtering and are yielded only when `includeBuildProvenance` is active.

The ORT PR (Phase 2) may expose build-script dependencies under a `buildscript:` prefix for upstream compatibility. This is documented as an **alias/mapping**: the internal `build:` prefix remains canonical, and the upstream `buildscript:` naming is treated as a compatibility alias, not a change to the internal contract.

## Constraints & Invariants

### I/O and Performance

- **Bounded Concurrency**: All supplemental I/O must use `Semaphore(parallelism)` or `flatMapMerge(parallelism)` to avoid overloading the filesystem (Invariant #14, #20). `parallelism` SHALL be sourced from the same environment-resolved value as the primary sync path (`resolveParallelism`, default `Runtime.getRuntime().availableProcessors()`, `SOURCES_VIEW_PARALLELISM` override, coerced to at least 1). A test MUST verify the limit is actually enforced (Semaphore/flatMapMerge), not merely `chunked(N)` (Invariant #14).
- **Threading**: All blocking calls must be wrapped in `withContext(Dispatchers.IO)` (Invariant #21).
- **Subprocesses**: Any external tool calls (including the pip double-run and any Gradle/Maven subprocess) must use timed `waitFor(timeout, unit)` and `destroyForcibly()` on timeout, wrapped in `withContext(Dispatchers.IO)` (Invariants #18, #21).
- **Pip double-run**: The `python-inspector` double-run (binary + source) used by the foundations is an external subprocess and is subject to the same bounded `parallelism` and timed `waitFor` enforcement.

### Data Safety

- **Manifest Integrity**: Deserialization of `manifest.json` must guard against UNC paths and enforce length limits (Invariant #17). The new `isSupplementary` boolean and `hasSupplementary` flag are validated with the same strictness as existing schema fields; any strings parsed from `python-inspector` or a supplementary service are validated (UNC rejection, length bounds) before `Path.of`, `Files.list`, or `resolve` (Invariant #17).
- **Bounded Parsed Maps**: In-memory maps of parsed Gradle plugin / Maven build-extension coordinates are bounded (maximum size or TTL) to avoid unbounded growth (Invariant #30).
- **Error Sanitization**: All exception messages propagating to the MCP client must be stripped of absolute filesystem paths (Invariant #24), including from supplementary services.
- **Cancellation**: `catch(Exception)` blocks must re-throw `CancellationException` (Invariant #25).

### Analysis Efficiency

- **Single-Scan Invariant**: Supplemental services must not trigger additional `findManagedFiles()` calls. They must either reuse the existing file list or operate on the project root independently of ORT's primary scan (Invariant #29).

### Tool Metadata

- If the `includeBuildProvenance` flag surfaces as an MCP tool argument, run `./gradlew :updateToolsList` to regenerate `docs/tools/*.md` and the LLM tool metadata; otherwise the tool descriptions must remain in sync with any tool signature change.

## Cross-Proposal Sequencing

- **Priority ordering**: this change depends on `dependency-analysis-foundations` (the unblocked change owning the `AnalyzerConfiguration` passthrough and `DependencyRequestOptions` prerequisites) and is decoupled from the `self-contained-tool-provisioning` (blocked tool-provisioning) feature, so Phase 1 does not wait on that blocked change.
- **Shared schema**: Both changes evolve `DependencyRequestOptions` and the `ViewManifest`; the `dependency-analysis-foundations` change owns the base schema and this change adds `includeBuildProvenance` and `isSupplementary` without conflict.
- **Combined validation**: Before either is synced/archived, run `openspec validate` for both changes together so overlapping `dependency-analysis` deltas reconcile.
- **ORT PR task**: The Phase 2 ORT PR is tracked as a milestone task in `tasks.md` (detailed in `NOTES-ORT-PR.md`), not a hidden internal dependency.
- **No divergence**: The supplementary services integrate through the analyze pipeline after the `dependency-analysis-foundations` `findManagedFiles`/config refactor (currently `DependencyAnalyzer.kt:164-168`); they must not reintroduce a hard-coded default `AnalyzerConfiguration()` in parallel.

## Phase 2: The ORT Dependency

Transitive closure of build dependencies is not feasible internally because ORT's current model only iterates `project.getConfigurations()` for primary dependencies. 

To support full provenance in Phase 2, a PR to ORT core is required to:
1. Implement a `buildscript:` alias/prefix/scope in the model (mapped to the internal `build:` scopes).
2. Allow `OrtModelBuilder` to iterate over `buildscript` configurations.
3. Extend `Maven.kt` to recognize `.mvn/extensions.xml` as a primary source of dependencies.
