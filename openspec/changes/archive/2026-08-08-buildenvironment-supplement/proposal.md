# Proposal: BuildEnvironment Supplement

## Why

The current Gradle plugin supplement in `GradlePluginSupplementService` scrapes `plugins { ... }` blocks and `buildscript.classpath` with regex heuristics (`plugins\{[^}]*\}`, last-dot `pluginId -> group:name` inference) and fabricates a `1.0.0` version when none is parsed. These heuristics produce wrong `purl-` CAS keys in `DependencySourcesDownloader.getCasKey`, miss transitive build dependencies entirely, and mishandle nested braces, comments, `kotlin("jvm")` aliases, and `apply` usage. Gradle itself resolves the buildscript classpath authoritatively via the `buildEnvironment` task, so we should parse its output instead of guessing.

## What Changes

### 1. buildEnvironment-Derived Resolution

- Replace the regex plugin/script scraper with parsing the stdout of `gradle buildEnvironment`, so supplementary build dependencies have real `group:name:version`, full transitive closure, and correct CAS keys.
- ProcessBuilder stdout scraping of `gradle buildEnvironment` is the primary mechanism: the resolved buildscript classpath is parsed directly from stdout with a single regex tree parser. No init script is used. The Gradle Tooling API is NOT used as the primary mechanism.
- Executable resolution prefers `projectRoot/gradlew[.bat]` when `file.isFile`, else `gradle` on PATH (`GradleExecutableResolver.findGradleExecutable(projectRoot)`).

### 2. Correct Package Mapping

- Parsed coordinates map to `Identifier(type="Maven", namespace=group, name=name, version=selected)` with `purl="pkg:maven/${group}/${name}@${version}"`, replacing the old `type="Gradle"` heuristic and eliminating fabricated `1.0.0` versions. Synthesized `Package`s have `binaryArtifact = sourceArtifact = vcs = EMPTY`.
- All direct and transitive buildscript-classpath packages are tagged under the same synthetic exact-match scope `build:gradlePlugins`, marked supplementary.

### 3. Always-On Integration (no gating)

- `SourcesViewService.sync` UNCONDITIONALLY invokes `gradlePluginSupplementService.resolve(projectRoot, managedFiles)` when ORT `findManagedFiles` reports one or more Gradle-managed files; the `if (options.includeBuildProvenance)` guard at `SourcesViewService.kt:107` is deleted.
- The trigger is ORT detection only: if `findManagedFiles` yields zero Gradle-managed files, discovery short-circuits to empty with no subprocess, no warning, and no synthesized scope. A `*.gradle`/`*.gradle.kts` on disk that ORT does not detect does not trigger.
- `DependencyRequestOptions.includeBuildProvenance` is deleted entirely (dead gating code) along with its call sites/if-branches. No new MCP tool argument is added — the sync tool is unconditionally build-aware, so no `:updateToolsList` run is needed.

### 4. Non-Fatal Failure Policy (best-effort, always-on)

- Discovery is online by default (`gradle buildEnvironment --console=plain --quiet`; `SOURCES_MCP_BUILD_ENV_OFFLINE=true` appends `--offline`), with a per-root timeout `SOURCES_MCP_BUILD_ENV_TIMEOUT_MS` (default 90000).
- Failures (non-zero exit, timeout, missing wrapper, network or daemon failure) degrade to an empty supplementary list with a sanitized warning; `sync` still succeeds. Supplementary failure is NOT `INTERNAL_ERROR`: the result keeps `isError=false`, the view is produced, and a sanitized warning is surfaced in BOTH `structuredContent.warning` and the human text above the view output (`Warning: Gradle build dependencies unavailable (<reason>): <sanitized>`); the `failedDependencies:` block is not populated (it remains reserved for materialization failures).
- Modeled as `sealed BuildEnvironmentResult { Success(packages), Failure(reason: NO_GRADLE|TIMEOUT|NETWORK|PARSE, sanitizedMessage) }`; callers always get empty on `Failure`. No retry; `NETWORK` vs `TIMEOUT` distinguished for observability. No automatic fallback to the regex parser (which would reintroduce `1.0.0`/last-dot errors); the fallback stays behind an optional `SOURCES_MCP_BUILD_ENV_FALLBACK_REGEX=true` env override (default false) for air-gapped emergencies.

### 5. Safety & Concurrency

- Preserves the existing subprocess invariants: timed `waitFor` + `destroyForcibly`, `withContext(Dispatchers.IO)`, `CancellationException` rethrow, bounded output (2 MiB / 20k lines / 500 coordinates per root), single `findManagedFiles` per sync, no `runBlocking` in shared utilities, UNC/length validation before `ProcessBuilder.directory()`, and read-only invocation with no mutation of the target build.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `dependency-analysis`: Gradle build-dependency discovery becomes an unconditional step of `SourcesViewService.sync` when ORT detects one or more Gradle-managed files (replacing the `includeBuildProvenance`-gated invocation); `build:gradlePlugins` now holds the full resolved buildscript classpath (direct + transitive) discovered via `buildEnvironment` (online by default), is absent when discovery yields zero coordinates or fails, and is never synthesized for projects ORT does not detect as Gradle.

## Impact

- **`GradlePluginSupplementService.kt`**: `discover` renamed to `resolve` (or overload kept); new `GradleBuildEnvironmentResolver` (suspend `resolve(projectRoot, managedFiles): List<Package>`), `BuildEnvironmentParseStrategy` (`RegexTreeParser`), `GradleExecutableResolver` (`findGradleExecutable`), `toPackageFromCoordinate`. `parsePluginsBlock`/`parseBuildscriptClasspath`/`collectGradleFiles` deleted (or gated behind the fallback flag). Subprocess updated to online args + increased timeout.
- **`SourcesViewService.kt`** (`:107,127,219`): `includeBuildProvenance` guard deleted; unconditional resolve; no second `findManagedFiles`.
- **`DependencyAnalyzer.kt` / `DependencyRequestOptions`**: `includeBuildProvenance` field deleted.
- **`DependencySourcesDownloader.kt`**: no code change — CAS keys become correct via the Maven type/purl; verify `ecosystemFor("Maven") -> JVM`.
- **`ViewModels.kt` / `ScopeFilterService.kt`**: `build:gradlePlugins` scope contract unchanged (spec wording only).
- **Environment configuration**: `SOURCES_MCP_BUILD_ENV_TIMEOUT_MS` (default 90000), `SOURCES_MCP_BUILD_ENV_OFFLINE` (default false), `SOURCES_MCP_BUILD_ENV_FALLBACK_REGEX` (default false), wired via constructor/env wrapper.

## Risks

- **Version-coverage risk**: the transitive-closure acceptance criterion is validated on the project's own Gradle wrapper version, not as a hard 3-version (7.6/8.10/9.6.1) guarantee. Broad version coverage remains a documented validation risk pending golden-sample capture before implementation (tracked in tasks phase 1).
- **Observability risk**: supplementary degradation deliberately does not surface as `INTERNAL_ERROR`; silent loss of `build:gradlePlugins` is only observable via the `structuredContent.warning` + human-text warning contract, so the warning path is asserted in tests (mocked-resolver integration case).
