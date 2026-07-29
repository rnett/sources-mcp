## Why

Raw dependency sources downloaded via ORT contain significant noise — wrapper directories, VCS metadata, IDE configs, compiled bytecode, minified files, documentation sites, lockfiles, and transpiled output — alongside original source code. This noise pollutes AI-agent context windows and degrades search relevance across all consumers of the CAS cache. A normalization pipeline is needed to filter this noise during download, producing clean, agent-ready sources per-dependency. KMP cross-artifact dedup (step 8 of NORMALIZATION.md) is explicitly deferred to a separate roadmap item.

## What Changes

- Introduce a composable `NormalizationStep` pipeline that runs per-dependency after ORT download but before CAS entry finalization
- Implement nine pipeline stages: Extraction & Base Flattening, Monorepo Isolation, Global Pruning, Ecosystem Detection, VCS Blacklisting, Targeted Pruning, Structural Reorganization, Finalization (CAS commit), with ecosystem-specific rules for NPM, Python, JVM, Cargo, and Go
- Replace the existing NoOp `NormalizationService` placeholder with `PipelineNormalizationService`
- Derive normalized CAS entries with key format `norm-v1-<rawCasKey>`, atomic writes, and per-key lock files; VCS raw keys include `vcsProcessed.path` to prevent collisions between subdirectories of the same repository and revision; normalized entries are evictable and re-derive from raw on next access
- Remove `NormalizationService` interface, `NoOpNormalizationService`, and legacy `postProcess()`/`flattenSubdirectory()` methods from `DependencySourcesDownloader`
- Update `SourcesViewService` to remove the normalization service constructor parameter
- Add 16 focused tests covering per-step behavior, pipeline integration, constructor and cache boundaries, VCS subdirectory key collisions, forced refresh, and normalization edge cases

## Capabilities

### New Capabilities
- `normalization-pipeline`: Per-dependency source normalization with composable steps, ecosystem detection, global pruning, VCS blacklist handling, targeted pruning, structural reorganization, and CAS-cached normalized generations

### Modified Capabilities
<!-- None — no existing requirement specs are being modified -->

## Impact

- **DELETE**: `NormalizationService.kt` (interface + NoOp implementation)
- **NEW package**: `dev.rnett.sources.mcp.normalization` — `NormalizationStep` interface, `NormalizationContext`, `Ecosystem` enum, `ProvenanceKind` enum, `PipelineNormalizationService`, and 7 step classes
- **MODIFY**: `DependencySourcesDownloader.kt` — add mandatory non-null `normalizationPipeline` parameter, normalized CAS key derivation (`norm-v1-<rawCasKey>`), VCS path-sensitive raw keys, force-redownload invalidation, and atomic write and commit logic; remove `postProcess()` and `flattenSubdirectory()`
- **MODIFY**: `SourcesViewService.kt` — remove `normalizationService` constructor parameter and line 119 call
- **MODIFY**: `SourcesMcpServer.kt` — construct `PipelineNormalizationService` with configured steps, inject into downloader
- **NEW tests**: 16 tests covering per-step behavior, golden-file fixtures, pipeline integration, CAS boundary cases, and normalization edge cases
- **MODIFY**: Existing test call sites for changed constructor signatures
