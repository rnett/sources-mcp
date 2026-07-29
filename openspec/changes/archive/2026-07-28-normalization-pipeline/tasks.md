## 1. Phase A — Core Infrastructure

- [x] 1.1 Create `dev.rnett.sources.mcp.normalization` package with `NormalizationStep` interface (`name`, `apply(NormalizationContext)`, `appliesTo(NormalizationContext)`), `NormalizationContext` data class (`workDir`, `packageId`, `ecosystem`, `provenance`, `vcsSubdirectory`), `Ecosystem` enum (UNKNOWN, NPM, PYTHON, JVM, CARGO, GO), and `ProvenanceKind` enum (ARTIFACT, VCS)
- [x] 1.2 Implement `PipelineNormalizationService` — constructor accepts list of `NormalizationStep`, iterates steps checking `appliesTo()` before calling `apply()`, handles errors with clear context (packageId, step name), preserves directory tree on failure
- [x] 1.3 Implement `ExtractionFlatteningStep` — detects single-entry work dirs, moves contents up one level; write unit tests with synthetic trees in `@TempDir` covering single wrapper, no wrapper, and multi-entry cases
- [x] 1.4 Wire `PipelineNormalizationService` into `DependencySourcesDownloader` as a mandatory non-null constructor parameter with no silent bypass; verify compilation
- [x] 1.5 Verify Phase A compiles: run `./gradlew compileKotlin` and all unit tests pass

## 2. Phase B — Global Steps

- [x] 2.1 Implement `GlobalPruningStep` with all exclusion patterns from NORMALIZATION.md (version control, IDE/editor configs, CI/CD, build configurations/wrappers, compiled bytecode and packaged `.jar` files, minified code, debugging artifacts, media/binary files, local environments, coverage reports); write unit tests
- [x] 2.2 Implement `EcosystemDetectionStep` — scans for manifest files per ecosystem manifest table, applies priority ordering (JVM > NPM > PYTHON > CARGO > GO); write unit tests for each ecosystem and UNKNOWN fallback
- [x] 2.3 Write golden-file fixture tests for `GlobalPruningStep`, `VcsBlacklistStep`, and `TargetedPruningStep` using predefined input/output directory snapshots (use pinned dependency coordinates or synthetic trees)
- [x] 2.4 Verify Phase B compiles: run `./gradlew compileKotlin` and all Phase B + Phase A tests pass

## 3. Phase C — Conditional Ecosystem Steps

- [x] 3.1 Implement `MonorepoIsolationStep` — VCS-only, isolates `vcsSubdirectory` path as new work root; write unit tests covering VCS vs artifact provenance, nested subdirectory paths
- [x] 3.2 Implement `VcsBlacklistStep` — VCS-only, removes documentation/sites, examples, test data, scripts, design assets, lockfiles per specification blacklist patterns; write unit tests covering each blacklist category
- [x] 3.3 Implement `TargetedPruningStep` — per-ecosystem rules: NPM (conditional on src/tsconfig presence), Python (remove egg-info/build/dist/dist-info), JVM (remove build/out/target/bin/classes), Cargo (remove target/Cargo.lock), Go (remove bin/obj/vendor); write unit tests per ecosystem
- [x] 3.4 Implement `StructuralReorganizationStep` — JVM-only, hoists `src/main/java/` and `src/main/kotlin/` to work dir root preserving inner packages and non-hoisted `src/` content such as `src/main/resources/`; write unit tests for Java layout, Kotlin layout, preserved resources, and missing-layout edge case
- [x] 3.5 Write golden-file fixture tests for `VcsBlacklistStep`, `TargetedPruningStep`, and `StructuralReorganizationStep` using predefined input/output directory snapshots (use pinned dependency coordinates or synthetic trees so output is deterministic)
- [x] 3.6 Verify Phase C compiles: run `./gradlew compileKotlin` and all Phase C + prior phase tests pass

## 4. Phase D — CAS Integration and Service Migration

- [x] 4.1 Add normalized CAS key derivation to `DependencySourcesDownloader` — compute `norm-v1-<rawCasKey>`, include `vcsProcessed.path` in VCS raw keys to prevent subdirectory collisions, check existence, and skip the pipeline if the normalized entry already exists
- [x] 4.2 Implement `normalizeAndCommit()` function — copy raw CAS entry to temp directory, run pipeline steps 1–7, write to `_tmp_<UUID>`, atomic move to normalized CAS key, acquire/release per-key lock file, ensure temp cleanup on every exit path
- [x] 4.3 Remove `postProcess()` and `flattenSubdirectory()` methods from `DependencySourcesDownloader`; remove the old NoOp normalization call at line 119
- [x] 4.4 Delete `NormalizationService.kt` (interface) and `NoOpNormalizationService.kt` — update all imports
- [x] 4.5 Remove `normalizationService` constructor parameter from `SourcesViewService`; verify no remaining references
- [x] 4.6 Update `SourcesMcpServer` composition root — construct `PipelineNormalizationService` with ordered step instances, inject into `DependencySourcesDownloader`
- [x] 4.7 Update all existing test call sites that reference changed constructor signatures (unit + integration); add `compileIntegrationTestKotlin` gate
- [x] 4.8 Implement force-redownload invalidation for both the raw CAS entry and the current normalized CAS entry so fresh bytes are downloaded and re-normalized; cover stale-entry behavior in tests

## 5. Phase E — Ecosystem Integration Tests

- [x] 5.1 NPM integration test — download lodash via ORT, verify wrapper directory stripped, `node_modules/` absent, `src/` content preserved
- [x] 5.2 Maven sources JAR integration test — download commons-lang3, verify flat Java package layout, no build artifacts
- [x] 5.3 Gradle integration test — download slf4j-api, verify expected source structure after JVM structural reorganization
- [x] 5.4 Cargo integration test — download serde, verify crate wrapper stripped, `target/` absent, valid Rust source layout
- [x] 5.5 Go module integration test — download a Go module, verify wrapper stripped, `vendor/` and `bin/` absent
- [x] 5.6 Python sdist integration test — verify `pkg-version/` wrapper stripped, `*.egg-info/` and `*.dist-info/` absent, clean `.py` source layout
- [x] 5.7 Run full verification: `./gradlew test integrationTest` — confirm all tests pass across phases A through E, including the 16 new pipeline integration, boundary, and edge-case tests
