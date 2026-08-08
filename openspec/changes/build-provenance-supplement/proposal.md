# Proposal: Build Provenance Supplement

## Why

Currently, the system identifies and resolves primary project dependencies. However, the "build" itself—specifically Gradle plugins, build-script dependencies, and Maven build extensions—remains a blind spot. These components execute with high privilege and often introduce significant transitive dependency chains that are not captured in standard project dependency analysis.

To achieve complete provenance, we must extend the analyzer to capture these supplementary build-time dependencies, treating them as first-class sources while isolating them from the primary project dependency view.

## What Changes

### 1. Supplementary Build Provenance

The system will now detect and materialize sources for build-time components:
- **Gradle Plugins**: Sources from `plugins { ... }` blocks, `buildscript.classpath` configurations, and `pluginManagement` settings.
- **Maven Build Extensions**: Sources defined in `.mvn/extensions.xml` and project-level build extensions.

### 2. Synthetic Build Scopes

To avoid polluting primary dependency views, build provenance is isolated using synthetic scopes with a canonical `build:` prefix:
- `build:gradlePlugins`: Captures build-script and plugin dependencies.
- `build:mavenExtensions`: Captures Maven extension dependencies.

These scopes are isolated from user-defined scopes and only appear when `includeBuildProvenance` is enabled. Matching for synthetic scopes is exact and transparent (Invariant #32). For Phase 2, the ORT PR may expose an upstream `buildscript:` prefix; that is an alias/mapping for compatibility — the internal `build:` prefix remains canonical.

### 3. Phase-Based Materialization

Due to the complexity of transitive build-dependency resolution in ORT, implementation is split:
- **Phase 1 (Internal)**: Materialize direct artifact sources identified by the build system. This is a lightweight, isolated implementation that avoids complex daemon interactions.
- **Phase 2 (Transitive via ORT)**: Full transitive closure of build dependencies, requiring upstream changes to ORT core (tracked as a milestone in `tasks.md` task 6.1, detailed in `NOTES-ORT-PR.md`).

### 4. Infrastructure and Guardrails

- **New Services**: `GradlePluginSupplementService` and `MavenBuildPluginService` will handle the discovery and source linking.
- **Performance**: I/O operations are bounded via `Semaphore(parallelism)`/`flatMapMerge(parallelism)` (with a test proving the limit is enforced), wrapped in `withContext(Dispatchers.IO)`, and utilize timed `waitFor(timeout)` for any subprocess calls.
- **Manifesting**: A new `isSupplementary` tag in the `ViewManifest`/`ViewDependency` marks these entries.
- **Configuration**: All behavior is gated by a new `DependencyRequestOptions.includeBuildProvenance` flag (default `false`). It is NOT added to `AnalyzerConfiguration`, which is ORT-owned and cannot carry the flag; `DependencyAnalyzer` translates it via `withPackageManagerOption` or internal branching.

### 5. Cross-Proposal Sequencing

This change depends on `dependency-analysis-foundations` (the unblocked change owning the `DependencyRequestOptions` data class and the `AnalyzerConfiguration`/`RepositoryConfiguration` pass-through plumbing, including secure-by-default setup.py analysis) for the dependency-analysis options/config plumbing. It is decoupled from the `self-contained-tool-provisioning` (blocked tool-provisioning) feature — `depends_on: [dependency-analysis-foundations]`, not on that blocked change. It reuses the same `DependencyAnalyzer` plumbing (no parallel divergence at `DependencyAnalyzer.kt:164-168`). The two changes' `dependency-analysis` spec deltas and `ViewManifest` evolution are reconciled before either is synced/archived.

## Capabilities

### New Capabilities
- `build-provenance`: Identify and materialize sources for build-time plugins and extensions.

### Modified Capabilities
- `dependency-analysis`: Extend analysis to include build-script and extension artifacts when requested.
- `mcp-server-bootstrap`: Register new configuration flags and potentially new tools for build-provenance inspection.

## Impact

This change introduces new service layers for build-component discovery, modifies the `ViewManifest` schema, and adds a new configuration toggle: `includeBuildProvenance` on `DependencyRequestOptions` (not on ORT's `AnalyzerConfiguration`). It creates a dependency on the ORT ecosystem for Phase 2. It does not modify existing primary dependency resolution logic but supplements it.
