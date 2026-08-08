# Tasks: Build Provenance Supplement

> Sequencing: this change depends on `dependency-analysis-foundations` for the dependency-analysis options/config plumbing (`DependencyRequestOptions` and the `AnalyzerConfiguration` passthrough it relies on) and is decoupled from the (blocked) `self-contained-tool-provisioning` tool-provisioning feature. Reconcile the shared `dependency-analysis` spec deltas before syncing/archiving either.

## 1. Analysis Framework Expansion

- [ ] 1.1 Add `includeBuildProvenance: Boolean` (default `false`) to `DependencyRequestOptions` (NOT `AnalyzerConfiguration`, which is ORT-owned and cannot carry the flag — `org.ossreviewtoolkit.model.config.AnalyzerConfiguration`, `ort` 92.0.0). `DependencyAnalyzer` translates it via `withPackageManagerOption` or internal branching.
- [ ] 1.2 Update `ViewManifest`/`ViewDependency` to include `isSupplementary: Boolean` (default `false`) and a `hasSupplementary` marker on the manifest.
- [ ] 1.3 Add `build:gradlePlugins` and `build:mavenExtensions` as reserved internal synthetic scopes; document exact-match scope transparency (Invariant #32) and the upstream `buildscript:` alias.

## 2. Gradle Plugin Supplement Implementation

- [ ] 2.1 Implement `GradlePluginSupplementService` for direct-artifact discovery.
- [ ] 2.2 Implement parser for `plugins { ... }` blocks and `buildscript.classpath` to extract coordinates (bounded in-memory map, Invariant #30).
- [ ] 2.3 Integrate `GradlePluginSupplementService` into the analysis pipeline, gated by `includeBuildProvenance`. Reuse the single `findManagedFiles()` scan — no additional scan (Invariant #29).
- [ ] 2.4 Map discovered artifacts to the `build:gradlePlugins` scope and mark as `isSupplementary = true`; validate any strings before `Path.of`/`resolve` (Invariant #17).

## 3. Maven Build Plugin Implementation

- [ ] 3.1 Implement `MavenBuildPluginService` for direct-artifact discovery.
- [ ] 3.2 Implement parser for `.mvn/extensions.xml` and `pom.xml` build plugins (bounded in-memory map, Invariant #30).
- [ ] 3.3 Integrate `MavenBuildPluginService` into the analysis pipeline, gated by `includeBuildProvenance`. Reuse the single `findManagedFiles()` scan — no additional scan (Invariant #29).
- [ ] 3.4 Map discovered artifacts to the `build:mavenExtensions` scope and mark as `isSupplementary = true`; validate any strings before `Path.of`/`resolve` (Invariant #17).

## 4. I/O and Safety Guardrails

- [ ] 4.1 Wrap all supplementary I/O in `withContext(Dispatchers.IO)` (Invariant #21).
- [ ] 4.2 Implement concurrency bounding for artifact retrieval using `Semaphore(parallelism)` or `flatMapMerge(parallelism)`, sourcing `parallelism` from `resolveParallelism` (env `SOURCES_VIEW_PARALLELISM`, default processor count, coerced to ≥1).
- [ ] 4.3 Apply timed `waitFor(timeout)` and `destroyForcibly()` to any external process invocations, wrapped in `withContext(Dispatchers.IO)` (Invariants #18, #21).
- [ ] 4.4 Verify that no `findManagedFiles()` calls are added within the supplementary services (Single-Scan Invariant #29).
- [ ] 4.5 Bound the in-memory parsed plugin/build-script coordinate maps (maximum size or TTL, Invariant #30).

## 5. Verification and Validation

- [ ] 5.1 Add unit tests for `GradlePluginSupplementService` with various `plugins {}` and `buildscript` configurations.
- [ ] 5.2 Add unit tests for `MavenBuildPluginService` with `.mvn/extensions.xml` and POM plugin configurations.
- [ ] 5.3 Add integration tests verifying `includeBuildProvenance = true` yields `build:` scopes while `false` excludes them.
- [ ] 5.4 Add a concurrency-limiter enforcement test: with `parallelism = N` and more than N supplementary artifacts, the observed peak concurrent downloads/materializations MUST NOT exceed N (Semaphore/flatMapMerge, NOT `chunked(N)` alone — Invariant #14).
- [ ] 5.5 Add a pip double-run concurrency test mirroring 5.4 for the `python-inspector` binary+source double-run.
- [ ] 5.6 Add a subprocess-timeout test verifying `waitFor(timeout, unit)` with `destroyForcibly()` on a hung external process (Invariant #18).
- [ ] 5.7 Add a `CancellationException` rethrow test: cancelling a supplementary service `catch(Exception)` path propagates `CancellationException` rather than converting it to an error (Invariant #25).
- [ ] 5.8 Add a manifest-safety test: `ViewManifest` with `isSupplementary`/`hasSupplementary` respects UNC/length guards, and supplementary/pip strings are rejected before `Path.of` (Invariant #17).
- [ ] 5.9 Verify `ViewManifest` serialization/deserialization preserves `isSupplementary` and respects UNC/length guards.
- [ ] 5.10 Run `openspec validate` for this change AND for `self-contained-tool-provisioning` together to confirm the overlapping `dependency-analysis` deltas reconcile.
- [ ] 5.11 If `includeBuildProvenance` surfaces as an MCP tool argument, run `./gradlew :updateToolsList` and regenerate `docs/tools/*.md` (and verify via `verifyToolsList`); otherwise keep tool descriptions in sync.
- [ ] 5.12 Run `./gradlew test integrationTest` to confirm no regressions across all ecosystems.

## 6. Phase 2 Milestone (ORT PR)

- [ ] 6.1 Track the upstream ORT PR (scope `buildscript:` alias, `OrtModelBuilder` iterating `buildscript` configurations, `Maven.kt` reading `.mvn/extensions.xml`) as a milestone (detailed in `NOTES-ORT-PR.md`); implement after Phase 1 is merged.
