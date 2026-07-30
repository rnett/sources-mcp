## 1. Phase 2b-i — Gate and Pairing

- [x] 1.1 Implement `KmpPlatformSuffixes` with the complete configured suffix registry, `endsWith` gate, suffix stripping, and platform-label normalization.
- [x] 1.2 Implement `KmpPairResolver` to index packages by group and name, derive common names from platform suffixes, emit one pair per common/platform combination, and preserve standalone artifacts when the common package or normalized CAS entry is missing.
- [x] 1.3 Define the in-memory package and pair inputs needed by the resolver without changing MCP-client-visible tool signatures.
- [x] 1.4 Add Power Assert unit tests covering every known suffix, JVM/JS/Wasm/Native target labels, one common artifact with multiple platforms, missing-common cases, missing-platform cases, and suffix false positives.
- [x] 1.5 Add a suffix-gate test proving that a package list without a known platform suffix returns the skip result without invoking filesystem-backed collaborators.
- [x] 1.6 Verify Phase 2b-i with the focused suffix and pairing test suite and confirm no view behavior changes occur before integration.

## 2. Phase 2b-ii — Content Deduplication and Cache

- [x] 2.1 Define `DedupResult` with immutable exclusions and suffix-renames collections, plus the triple key `(commonNormalizedCasKey, platformNormalizedCasKey, platformLabel)`.
- [x] 2.2 Implement `ContentDedupCalculator` to walk normalized CAS trees on `Dispatchers.IO`, hash files byte-for-byte, index common content hashes, and produce exclusions, suffix renames, and untouched platform files.
- [x] 2.3 Implement platform suffix-name generation for final extensions, no-extension files, multi-dot names, and hyphenated labels.
- [x] 2.4 Add the bounded access-ordered in-memory cache with configurable maximum size, atomic `computeIfAbsent` behavior, and natural misses when either CAS key changes.
- [x] 2.5 Implement per-pair fail-open handling around calculator and cache computation, including `CancellationException` propagation and coordinate-only warning data.
- [x] 2.6 Add temporary-directory Power Assert tests for content-only exclusion (identical content at different paths is excluded), different-content collisions, platform-only files, suffix naming, cache hits, key changes, cap eviction, LRU access ordering, and concurrent single computation.
- [x] 2.7 Verify Phase 2b-ii with the focused content, cache, concurrency, and failure tests and inspect that neither normalized CAS tree is mutated.

## 3. Phase 2b-iii — Exclusion Linking

- [x] 3.1 Define `ArtifactLinkPlan` to represent the directory-junction fast path and the constructed-directory path with per-file exclusions and link operations.
- [x] 3.2 Integrate the suffix gate, pair resolver, calculator, and cache into `SourcesViewService` after normalized downloads complete and before artifact links are created.
- [x] 3.3 Update artifact materialization so affected platform artifacts receive real directories with excluded files omitted while unaffected artifacts continue using directory junctions.
- [x] 3.4 Keep common artifacts and standalone platform artifacts linked exactly as before when no dedup result changes their plan.
- [x] 3.5 Add an integration fixture containing a common artifact and a platform artifact whose file content matches a common file (identical bytes, possibly at a different relative path).
- [x] 3.6 Verify the integration fixture after `sync()` by asserting the duplicate source appears once in the session view and once in search results, while all unique sources remain available.
- [x] 3.7 Verify Phase 2b-iii with the focused view-assembly integration tests and confirm manifest writing occurs after link materialization.

## 4. Phase 2b-iv — Platform Suffixing

- [x] 4.1 Extend constructed-directory materialization so differing same-path platform files are exposed under names such as `Actuals.jvm.kt`, `Actuals.js.kt`, and `Actuals.ios-arm64.kt`.
- [x] 4.2 Preserve original relative paths for platform-unique files and point renamed per-file links at their original immutable normalized CAS files.
- [x] 4.3 Implement the Windows fallback that copies every retained file for affected constructed-directory artifacts when per-file symlink creation is unavailable, without copying excluded content.
- [x] 4.4 Add integration tests for JVM and hyphenated labels, extension insertion, no-extension names, multi-dot names, and coexistence of common and suffixed platform files.
- [x] 4.5 Add golden-file coverage for the expected KMP session-view tree, suffixed filenames, omitted duplicates, and link or copy targets.
- [x] 4.6 Verify Phase 2b-iv on Windows through both the junction path and the per-file-link or copy-fallback path, and confirm search indexes the suffixed names correctly.

## 5. Phase 2b-v — Hardening and Documentation

- [ ] 5.1 Finalize cache boundedness and access-ordered LRU eviction behavior, including validation of the configured maximum entry count.
- [ ] 5.2 Add a concurrency test proving concurrent `sync()` calls compute a given pair once and receive consistent link plans without corrupting the session view.
- [ ] 5.3 Add a fail-open integration test that forces one pair to fail, verifies both artifacts remain linked and searchable, and checks that the warning contains coordinates but no absolute paths.
- [ ] 5.4 Add a regression test for a non-KMP project proving deduplication performs zero additional filesystem I/O and preserves existing `sync()` behavior and timing characteristics.
- [ ] 5.5 Add a real KMP integration project configured with explicit `jvm()`, `js(IR) { browser() }`, and `wasmWasi { nodejs() }` targets, and verify common duplicates, platform-only actual files, and suffixed collisions.
- [ ] 5.6 Document the supported KMP deduplication behavior in the applicable skill and tool descriptions, including fail-open behavior, suffix rules, cache scope, and current non-goals.
- [ ] 5.7 Run `./gradlew :updateToolsList` only if tool descriptions or metadata changed, then verify generated metadata is synchronized.
- [ ] 5.8 Run the complete verification suite with `./gradlew test integrationTest` and confirm all Phase 2b unit, integration, golden-file, concurrency, Windows, and regression tests pass.
