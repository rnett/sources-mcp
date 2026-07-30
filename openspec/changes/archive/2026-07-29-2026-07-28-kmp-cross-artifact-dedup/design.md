## Context

Kotlin Multiplatform (KMP) libraries publish their sources as one common artifact plus one artifact per target. For example, `kotlinx-coroutines-core` carries the `commonMain` sources, while `kotlinx-coroutines-core-jvm`, `kotlinx-coroutines-core-js`, and the native variants carry target-specific sources. When a consumer resolves the JVM target, ORT frequently resolves both the common artifact and the `-jvm` artifact into the dependency graph. The current view-assembly code links every resolved artifact under its own directory with a directory junction, so the same source file can appear twice in the session view and in search results: once from the common artifact and once from the platform artifact.

Phases 0, 1, and 2a are complete. Phase 2a delivered a per-dependency normalization pipeline that runs during CAS download. Steps 1 through 7 and step 9 are implemented, and each artifact produces a normalized CAS entry keyed `norm-v1-<rawCasKey>`. Step 8 of the `NORMALIZATION.md` pipeline was explicitly deferred because it cannot be expressed as a per-dependency transform. Cross-artifact deduplication needs to see the full resolved package set, and that set only exists at view-assembly time, after ORT resolution and after every artifact has been downloaded and normalized.

This phase implements step 8 plus the related KMP platform-suffixing behavior. The governing requirements are in `NORMALIZATION.md` section 4.C:

- A platform-specific file that is identical to a `commonMain` file must be discarded so it does not appear twice.
- The common artifact is kept as-is. The target artifact contributes only the platform-specific sources not already present in the common artifact.
- Deduplication is content-based (byte-for-byte), not name-based.
- No source file may appear twice in search results or the session view.
- Gradle configurations ending in `DependenciesMetadata` must not drive primary source resolution (already handled upstream; restated here for completeness).

The core constraint shaping the design is CAS immutability. Normalized CAS entries are read-only and shared across sessions. Deduplication therefore cannot rewrite a CAS entry; it can only change how a session view links to the entries it already has.

Supersession note: the roadmap describes step 8 as operating "post-symlink creation." This design supersedes that phrasing with a pre-symlink planning step (Decision 1, section 3). The roadmap's wording reflected an early framing; the settled architecture performs deduplication *before* links are created so that excluded files are never materialized. The roadmap entry should be annotated accordingly when this change is archived.

## Goals / Non-Goals

### Goals

- Remove duplicate source files that appear in both a KMP common artifact and its platform artifact, in both the session view and search results.
- Apply platform suffixing to platform-specific files that collide by path with a common file but differ in content (for example `Actuals.kt` becomes `Actuals.jvm.kt`).
- Impose zero filesystem I/O on projects that have no KMP platform artifacts (lazy detection).
- Fail open: if deduplication fails for a pair, both artifacts are linked exactly as they are today, and sources remain available.
- Cache deduplication results in memory with a bounded size and natural, content-driven invalidation.

### Non-Goals

- No persistent or on-disk deduplication cache. The upgrade path is documented but not built.
- No mutation of immutable CAS entries.
- No intra-artifact deduplication. That is Phase 2a territory.
- No semantic or AST-level comparison. Matching is byte-for-byte content only.
- No deduplication between two platform artifacts (for example `-jvm` versus `-js`). Deduplication is common-centric.
- No change to ORT resolution, the dependency graph, or the MCP tool surface visible to clients.

## Architectural Decisions

### Decision 1: Integration as a pre-symlink planning step

**Choice**: Deduplication runs inside view assembly, after all artifacts are downloaded and normalized and before junctions are created. The loop becomes: plan, dedup, symlink.

**Rationale**: Deduplication needs the full package list (only available post-resolution) and should influence how links are created so no work is wasted. Doing it before linking means excluded files are simply never linked.

**Rejected alternative A**: Dedup during per-dependency normalization (CAS level). Impossible in practice, because a single artifact's normalization cannot know which other artifacts will resolve into the same view.

**Rejected alternative C**: Dedup after symlinks are created. This links duplicates and then removes or rewrites them, wasting I/O and creating a window of inconsistent view state.

**Consequence**: The view-assembly link step gains a planning input (a per-artifact link plan). The CAS download path and `DependencySourcesDownloader` are unchanged.

### Decision 2: Pair identification by naming convention

**Choice**: A platform artifact is matched to its common artifact by group (namespace), name prefix, and a known platform suffix. The suffix list is the trigger only; the content-hash comparison is the real gate.

**Rationale**: KMP publishing follows a strict `<base>-<target>` naming convention, so stripping a known suffix and matching on `(group, baseName)` reliably recovers the common artifact. A false positive (a non-KMP artifact that happens to end in `-jvm`) is harmless, because a file is only removed when it is byte-for-byte identical to a file in the supposed common artifact.

**Rejected alternative**: Publish-metadata or Gradle-module-metadata driven pairing. More accurate but requires new parsing, new failure modes, and ecosystem-specific logic for marginal gain.

**Consequence**: The suffix list becomes load-bearing configuration and must be maintained as new KMP targets appear. The suffix registry must apply longest-match precedence when multiple suffixes match a single name. This is an explicit algorithm rule (section 4, step 2), not an implementation detail.

Known platform suffixes (the trigger set):
`-jvm`, `-js`, `-wasm-js`, `-wasm-wasi`, `-android`, `-androidnative-arm32`, `-androidnative-arm64`, `-androidnative-x64`, `-androidnative-x86`, `-ios-arm64`, `-ios-simulatorarm64`, `-ios-x64`, `-macos-arm64`, `-macos-x64`, `-tvos-arm64`, `-tvos-simulatorarm64`, `-tvos-x64`, `-watchos-arm64`, `-watchos-simulatorarm64`, `-watchos-x64`, `-watchos-x86`, `-linux`, `-linux-x64`, `-linux-arm64`, `-linux-arm32hfp`, `-mingw-x64`, `-mingw-x86`

### Decision 3: In-memory-only cache

**Choice**: Deduplication results are cached in a bounded in-memory map inside `SourcesViewService`, keyed by the pair of normalized CAS keys.

**Rationale**: CAS keys are content hashes. If either artifact's content changes, its CAS key changes, the pair key changes, and the lookup misses. Invalidation is therefore automatic and correct with no explicit eviction logic tied to content. In-memory storage is sufficient for a local, single-process dev server.

**Rejected alternative**: Persistent metadata cache. Adds disk format, migration, and corruption concerns for a result that is cheap to recompute and already self-invalidating. Documented as an upgrade path, not built now.

**Consequence**: The cache is process-local and lost on restart. This is acceptable.

### Decision 4: Per-file links for colliding files

**Choice**: CAS entries are immutable, so files cannot be renamed inside a junction. For a platform artifact that has collisions, the view directory is materialized with per-file links: colliding files get the suffixed name and point at the original CAS file, excluded files are omitted, and the rest keep their original relative paths. A platform artifact with no exclusions and no suffix collisions keeps the single directory junction.

**Refinement for coherence**: A single directory junction mounts the entire subtree and cannot coexist with per-file links in the same directory. Therefore the junction approach is applied at artifact granularity: an artifact with any dedup requirement is fully materialized as a constructed directory of per-file links. An artifact with no dedup requirement keeps its single directory junction. This preserves the intent (junction fast path for the common case, per-file cost only where required).

**Rationale**: This confines the cost of per-file linking to the small set of artifacts that actually need deduplication, while preserving the current junction fast path for everything else.

**Rejected alternative**: Always materialize per-file links for every artifact. Wasteful; the overwhelming majority of artifacts are not KMP platform artifacts.

**Windows fallback**: once an artifact enters constructed-directory materialization (because it has exclusions or suffix renames), every retained file in that artifact must be represented in the constructed directory. Where per-file symlinks or hard links are available (Developer Mode enabled, or running as admin), use them for all retained files. Where they are unavailable, fall back to regular file copies for **every** retained file in that artifact — not only the colliding (suffixed) ones. A constructed directory that omits non-colliding files is a broken view; the fallback must produce a complete, self-contained directory tree. Non-colliding artifacts (those with no exclusions and no suffix renames) still use the single directory junction and are unaffected by this fallback.

### Decision 5: Non-KMP handling via lazy suffix gate

**Choice**: Before any filesystem work, scan the in-memory package list for any name ending in a known platform suffix. If none matches, skip deduplication entirely.

**Rationale**: The scan is O(n) string operations over data already in memory and costs nothing. It guarantees that the common case (a non-KMP project) incurs zero additional I/O.

**Rejected alternative**: Always run pair identification and tree walking. Would touch the filesystem for every project.

**Consequence**: The gate is the entry condition for the whole dedup path and must be checked first in the flow.

### Decision 6: Fail open with structured warning

**Choice**: If deduplication fails for a specific pair, include both artifacts as-is (pre-Phase-2b behavior) and log a server-side warning that identifies the dependency by coordinates.

**Rationale**: The core contract of this server is that sources are always available. Deduplication is an optimization; it must never cause sources to disappear or `sync()` to fail.

**Rejected alternative**: Fail closed (abort `sync()` or drop the artifact). Violates the availability contract.

**Consequence**: Warning logs carry dependency coordinates (`pkg.id.toCoordinates()`), never absolute filesystem paths.

## Algorithm: KMP Pair Identification

Input: the resolved package list for the view, where each package has coordinates (group/namespace, name, version) and a normalized CAS key.

1. Suffix gate: iterate the package list and test each `name` against the suffix set with `endsWith`. If no package matches, return "no KMP pairs" and skip all dedup work.
2. **Suffix resolution (longest-match precedence):** for each package name, test all suffixes in the registry. If multiple suffixes match (for example `library-wasm-js` matches both `-js` and `-wasm-js`), select the **longest** matching suffix. This is the greedy, deterministic rule: the longest suffix always wins. The selected suffix determines both the `baseName` (name with that suffix stripped) and the `platformLabel` (suffix without its leading hyphen). If no suffix matches, the package is not a platform artifact and is skipped.
3. Index packages by `(group, name)` for O(1) lookup.
4. For each platform package `P` with its resolved suffix `S` and `platformLabel` from step 2:
   - Compute `baseName = P.name` with the trailing `S` removed (the `platformLabel` was already derived in step 2).
   - Look up the common package `C = (P.group, baseName)`.
   - If `C` exists and `C` has a normalized CAS entry, emit a pair `(C, P, platformLabel)`.
   - If `C` does not exist, or `C` failed to download, treat `P` as a standalone artifact (no pair, link as-is, fail-open).
5. A single common artifact can pair with many platform artifacts. Each pair is processed independently.

Naming is only the trigger. A pair merely enables a comparison; nothing is removed until the content-hash gate passes. This is what makes a suffix false positive safe.

## Algorithm: Content-Based Dedup

For each pair `(C, P, platformLabel)`, compute a `DedupResult` describing what to do with the platform artifact `P`.

1. Cache lookup first: key `(C.casKey, P.casKey, platformLabel)`. On hit, reuse the cached `DedupResult` and skip the tree walk.
2. Walk the normalized CAS tree of `C` and build two indices:
   - `commonContentHashes: Set<contentHash>` — the content hash of every file in the common artifact, regardless of path.
   - `commonPaths: Set<relativePath>` — the relative path of every file in the common artifact.
3. Walk the normalized CAS tree of `P`. For each file at `relativePath` with `contentHash`:
   - **Exclusion rule (content-only):** if `contentHash ∈ commonContentHashes`, add `relativePath` to `exclusions`. The file is byte-for-byte identical to *some* file in the common artifact; it is a duplicate and must not appear in the platform view. Path is irrelevant to this decision.
   - **Suffix rule (path collision, distinct content):** else if `relativePath ∈ commonPaths`, add `relativePath` to `suffixRenames` mapped to its suffixed name (section 6). The file occupies the same logical location as a common file but differs in content (the `expect`/`actual` case); it is kept under the platform-suffixed name.
   - **Otherwise** the file is unique to the platform artifact in both content and location. Keep it under its original name.
4. Store `DedupResult(exclusions, suffixRenames)` in the cache under `(C.casKey, P.casKey, platformLabel)`.

Exclusion-rule rationale: `NORMALIZATION.md` section 4.C states "Compare file contents (not just names) between common and target artifacts. If a file in the target artifact is byte-for-byte identical to a file in the common artifact, it MUST be excluded." This is a content-only gate with no same-path restriction. A platform file whose bytes match any common file is a duplicate regardless of where it sits in the tree. This is the conformant reading.

## Algorithm: Platform Suffixing

Suffix naming inserts the platform label before the final file extension:
- `Actuals.kt` with label `jvm` becomes `Actuals.jvm.kt`.
- `Actuals.kt` with label `ios-arm64` becomes `Actuals.ios-arm64.kt`.
- A file with no extension appends the label: `README` becomes `README.jvm`.

The platform label is the suffix without its leading hyphen, lowercased as published (`jvm`, `js`, `wasm-js`, `ios-arm64`).

Materialization per platform artifact `P`:
- If `P` has empty `exclusions` and empty `suffixRenames`: create the normal single directory junction to `P`'s normalized CAS entry.
- Otherwise: create a real directory for `P` and populate it with per-file links:
  - Files in `exclusions`: omitted (no link).
  - Files in `suffixRenames`: a per-file link whose name is the suffixed name, pointing at the original CAS file path.
  - All other files: per-file links preserving their original relative paths.

## State Machine / Flow

The dedup step is woven into the existing `sync()` view-assembly flow. The download and normalization path (Phase 2a) is unchanged.

1. `sync()` resolves packages via ORT and downloads/normalizes each through the Phase 2a pipeline, collecting the `ViewDependency` list with normalized CAS keys.
2. Suffix gate over the package list. No match: link every artifact with a directory junction (current behavior) and write the manifest. Dedup is skipped with zero filesystem I/O.
3. Match present: run pair identification, then compute a `DedupResult` per pair, cache-first. Aggregate results into a per-artifact link plan keyed by platform CAS key.
4. Link phase: for each dependency, consult its link plan. A plan with content triggers the constructed-directory path; everything else uses the directory junction.
5. Write `manifest.json`.

Any exception inside a pair's computation is caught per pair, re-throwing `CancellationException` first, logging a sanitized warning, and falling back to "link both as-is" for that pair.

## Caching

Structure: a bounded `ConcurrentHashMap<Triple<String, String, String>, DedupResult>` held by `SourcesViewService`.
- Key: `(commonNormalizedCasKey, platformNormalizedCasKey, platformLabel)`.
- Value: `DedupResult(exclusions: Set<String>, suffixRenames: Map<String, String>)`.

The `platformLabel` component is required because `suffixRenames` embeds the label in the suffixed filename (for example `Actuals.jvm.kt` versus `Actuals.js.kt`). Two platform artifacts with identical normalized content but different targets (for example a `-jvm` and a `-js` artifact that happen to share the same bytes) would produce different rename targets. Omitting the label from the key would allow a cache hit to return renames stamped with the wrong platform, corrupting the view. CAS-key invalidation still applies: a content change in either artifact changes its CAS key and forces a miss.
- Invalidation: CAS keys are content hashes. A content change in either artifact produces a new CAS key, a new pair key, and a cache miss.
- Boundedness (Cache Boundedness Rule): the map is capped at **100 entries** (matching the existing `MAX_CACHE_SIZE` constant in `SourcesViewService`). Eviction is **LRU (access-ordered)**: the eldest-accessed entry is evicted on insert past the cap. Implementation is a bounded access-ordered `LinkedHashMap` guarded for thread safety. If a caller supplies a configuration value exceeding 100, the value is silently clamped to 100; no error is raised. The cap and policy are documented as a local-dev assumption appropriate for a single-process server; 100 entries comfortably covers the KMP pair count of any realistic dependency graph (a project with 50 KMP libraries and 2 targets each produces 100 pairs).
- Concurrency: compute a pair's result with `computeIfAbsent` so concurrent `sync()` calls for the same pair compute it once.
- Upgrade path: persist `DedupResult` as metadata alongside the CAS, keyed by the same pair, invalidated by CAS-key change. Deferred — the in-memory cache is already correct and cheap to recompute.

## API Changes

No MCP-client-visible tool signatures change. The changes are internal to view assembly.

- `SourcesViewService`: gains a bounded dedup cache and a collaborator for dedup. Add a constructor parameter for the cache max size with a sensible default.
- New internal components:
  - `KmpPlatformSuffixes`: the suffix registry, `endsWith` gate, suffix stripping, and platform-label normalization.
  - `KmpPairResolver`: turns the package list plus suffix registry into `(common, platform, label)` pairs.
  - `ContentDedupCalculator`: walks two normalized CAS trees and produces a `DedupResult`. This is the only component that does filesystem I/O for dedup, dispatched to `Dispatchers.IO`.
  - Data types: `Triple<String, String, String>` for the dedup cache key, `DedupResult(exclusions: Set<String>, suffixRenames: Map<String, String>)`, and `ArtifactLinkPlan` (junction versus constructed directory with per-file operations).
- Link helper: the existing "create a junction per dependency" step becomes a strategy that consults the `ArtifactLinkPlan` and chooses junction or constructed directory.
- `DependencySourcesDownloader`: unchanged.
- `ViewDependency` and `manifest.json`: no required field changes.
- Single-Scan Rule: dedup operates only on already-downloaded normalized CAS entries and never calls ORT `findManagedFiles()`, so it adds no ORT scans to `sync()`.

## Phased Implementation Plan

### Phase 2b-i: Gate and Pairing (pure, in-memory)
Implement `KmpPlatformSuffixes` and `KmpPairResolver`. No view behavior change yet. Unit tests cover the full suffix list, multi-platform pairing, missing-common, and missing-platform cases, and the no-KMP short-circuit.

### Phase 2b-ii: Content Dedup and Cache
Implement `ContentDedupCalculator`, `DedupResult`, and the bounded in-memory cache with `computeIfAbsent` and fail-open. Unit tests use temporary directory trees standing in for normalized CAS entries.

### Phase 2b-iii: Exclusion Linking
Integrate the link plan so excluded files are omitted via the constructed-directory path for affected artifacts. Integration test on a KMP project asserts a duplicate file appears once in the view and once in search.

### Phase 2b-iv: Platform Suffixing
Implement suffixed per-file links and the Windows copy fallback. Integration and golden-file tests assert `Actuals.jvm.kt`-style names and correct targets.

### Phase 2b-v: Hardening and Docs
Cache boundedness and LRU eviction. A concurrency test. A fail-open test (forced pair failure logs a sanitized warning and links both artifacts). Skill and tool-description updates and `./gradlew :updateToolsList` if any tool metadata changed.

## Verification Strategy

Unit tests (Power Assert):
- Suffix gate: a package list with no platform suffix returns "skip" and performs zero filesystem calls.
- Pair identification: every suffix in the list; one common with several platform artifacts; platform artifact with no common; common with no platform.
- Suffix precedence: `library-wasm-js` resolves to base `library`, label `wasm-js` (not base `library-wasm`, label `js`). `core-linux-arm64` resolves to base `core`, label `linux-arm64` (not `linux`).
- Content dedup: a platform file whose content is identical to a common file *at a different relative path* is excluded; a platform file at the same path as a common file but with different content is kept and suffixed; a platform file unique in both content and path is untouched.
- Suffix naming: extension insertion, no-extension append, multi-dot names, hyphenated labels.
- Cache: hit reuses the result; a changed CAS key misses; eviction at the cap; concurrent calls compute a given pair once.

Integration tests:
- A real KMP test project configured per project mandates (explicit `jvm()`, `js(IR) { browser() }`, and `wasmWasi { nodejs() }` targets), resolving a common artifact plus its `-jvm` artifact. After `sync()`, assert the view contains common files exactly once, platform-only `actual` files are present and suffixed, and duplicates are absent.
- Fail-open: force a dedup failure for one pair and assert both artifacts are linked, sources are searchable, and a warning is logged with coordinates and no absolute paths.
- Windows: exercise the junction path and the copy-fallback path.
- Regression: a non-KMP project's `sync()` behavior and timing are unchanged.

Golden-file tests: capture the expected view tree and manifest for a fixture KMP project and compare against it.

## Assumptions and Open Questions

### Assumptions
- Exclusion means identical content hash, irrespective of relative path. Consequence: a platform file that duplicates common content at a different tree location is still removed. This is the conformant reading of `NORMALIZATION.md` section 4.C. Two files with identical content at different paths *within the same artifact* are not deduplicated (intra-artifact dedup remains Phase 2a territory); the content-only rule applies strictly across the common/platform boundary.
- Dedup reads already-normalized CAS entries produced by Phase 2a.
- The platform label is inserted before the final file extension.
- The cache value carries both exclusions and suffix renames.
- The session view lays out artifacts in per-dependency directories.
- Search integration: the session view is materialized on disk with suffixed filenames. Standard filesystem search tools index the view directory transparently. No explicit search-index contract or awareness is required.
- The server is a local, single-process dev tool.

### Open Questions
None — all previously open questions are closed in the decisions above.
