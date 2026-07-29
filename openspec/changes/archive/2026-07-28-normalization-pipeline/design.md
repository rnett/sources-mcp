## Context

Raw dependency sources downloaded via ORT contain significant noise — wrapper directories, VCS metadata (`.git`, `.svn`), IDE configs (`.idea`, `.vscode`), compiled bytecode (`*.class`, `__pycache__`), minified files (`*.min.js`), sourcemaps, media assets, local environment files, CI/CD configs, coverage reports, documentation sites, example code, test fixtures, lockfiles, and transpiled output — all sitting alongside original source code in the CAS cache. This noise pollutes AI-agent context windows, wastes storage, and degrades search relevance across all downstream consumers.

The current `NormalizationService` is a NoOp placeholder that does nothing. There is no structured pipeline to filter this noise during download or before CAS entry finalization.

## Goals / Non-Goals

**Goals:**
- Implement a composable `NormalizationStep` pipeline running per-dependency after ORT downloads and extracts raw sources, operating on the committed raw CAS entry to produce a derived normalized CAS entry
- Cover pipeline steps 1–7 and step 9 of NORMALIZATION.md: Extraction & Base Flattening, Monorepo Isolation, Global Pruning, Ecosystem Detection, VCS Blacklisting, Targeted Pruning, Structural Reorganization, and Finalization (CAS commit)
- Produce clean, agent-ready normalized sources as derived CAS entries keyed by `norm-v1-<rawCasKey>`
- Cache normalized generations atomically with per-key locking; normalized entries are evictable and re-derive from raw on next access
- Replace the NoOp `NormalizationService` entirely with `PipelineNormalizationService`
- Provide comprehensive coverage through 16 new tests spanning per-step behavior, golden-file fixtures, pipeline integration, constructor and cache boundaries, VCS key collisions, forced refresh, and edge cases

**Non-Goals:**
- KMP cross-artifact deduplication (step 8 of NORMALIZATION.md) — deferred to a separate roadmap item
- KMP platform suffixing — deferred
- Modifying raw CAS entries — raw entries remain immutable source of truth
- Any normalization logic that requires cross-dependency analysis

## Decisions

### Decision 1: Pipeline Architecture — Composable Steps
**Choice**: Each normalization stage implements `NormalizationStep` interface with `name`, `apply(context)`, and `appliesTo(context)` methods. A `PipelineNormalizationService` iterates steps, checks `appliesTo()` before calling `apply()`.

**Rationale**: This allows ecosystem-specific, provenance-specific, and VCS-specific steps to opt-in conditionally. It keeps each step focused and independently testable. Alternative approaches (monolithic service, decorator chain) either couple concerns or add unnecessary indirection.

### Decision 2: CAS Lifecycle — Two-Stage Commit (Raw First, Then Normalized)
**Choice**: The system uses a two-stage commit model. The raw CAS entry is committed first as the immutable source of truth. The normalized entry is then derived from a copy of the raw entry and committed separately under a `norm-v1-` prefixed key.

**State Machine:**

1. **Raw miss**: ORT downloads and extracts sources into a temp directory → the raw extraction is committed to CAS under its content-hash key (immutable) → normalization proceeds from a copy of the raw entry.
2. **Raw hit**: The raw CAS entry already exists → skip download → normalization proceeds from a copy of the raw entry.
3. **Normalized miss**: Copy the raw CAS entry to a temp work directory (`_tmp_<UUID>`) → run the full pipeline → atomic-move the result to the final normalized key `norm-v1-<rawCasKey>`.
4. **Normalized hit**: The normalized CAS entry already exists → return the normalized path directly; no pipeline execution.
5. **Commit order**: Raw is always committed before normalized. The normalized entry is derived from raw and never the reverse.
6. **Downloader return path**: `DependencySourcesDownloader.downloadSources()` always returns the path to the **normalized** CAS entry. On a normalized hit, it returns immediately. On a normalized miss, it derives the normalized entry (from raw) and then returns the normalized path.
7. **Failure semantics**: A failed normalization leaves the raw CAS entry intact and usable. The normalized entry is simply absent. The next access retries normalization from the raw entry. No partial normalized entries are ever visible to consumers (atomic move guarantees this).
8. **View `sourcesDir`**: Session views symlink/junction to the **normalized** CAS entry path (`norm-v1-<rawCasKey>`), never to the raw entry.

**Rationale**: The raw CAS entry must remain immutable as the source of truth. Normalized output is a derived, evictable generation. This two-stage model preserves raw provenance for re-derivation on pipeline version bumps while ensuring consumers only ever see clean, normalized sources. Alternative (normalize-before-commit, where the CAS entry IS the normalized output) was rejected because it destroys the raw source and makes pipeline evolution impossible without re-downloading.

### Decision 3: Normalized CAS Key Format — `norm-v1-<rawCasKey>`
**Choice**: Normalized entries use a prefixed key `norm-v1-` followed by the raw CAS key, where `v1` encodes the pipeline version. Artifact raw keys use the available artifact hash. VCS raw keys include the sanitized VCS type, URL, revision, and `vcsProcessed.path`, so packages sourced from different subdirectories of the same repository and revision cannot collide.

**Rationale**: Prefix makes it explicit that this is a derived generation. The version constant enables safe pipeline evolution — bump to `v2` when steps change incompatibly, triggering re-derivation of all normalized entries. Alternative: a separate metadata table, which adds complexity for a local-dev-only server.

### Decision 4: Atomic CAS Writes
**Choice**: Write normalized output to a temp directory (`_tmp_<UUID>`), then use `atomicMoveIfAbsent` to commit to the final normalized CAS key. Per-key lock files prevent concurrent derivation.

**Rationale**: Ensures views never observe partial normalized entries. Force redownload deletes both raw and normalized entries, triggering full re-derive. Alternative: in-place modification, which violates CAS immutability.

### Decision 5: Service Migration — Delete Interface, Inject Pipeline Directly
**Choice**: Remove `NormalizationService` interface and `NoOpNormalizationService`. Add `normalizationPipeline: PipelineNormalizationService` as a mandatory constructor parameter on `DependencySourcesDownloader`. Remove `normalizationService` from `SourcesViewService`. Update `SourcesMcpServer` composition root.

**Rationale**: The interface added indirection for a single implementation. With a composable pipeline architecture, direct injection is clearer. Removing `postProcess()` and `flattenSubdirectory()` consolidates all normalization logic into the pipeline. The pipeline is mandatory — there is no nullable bypass or optional normalization path.

### Decision 6: `PipelineNormalizationService.normalize()` Is a Blocking Function
**Choice**: `PipelineNormalizationService.normalize()` is a non-suspend, blocking function. It performs synchronous filesystem I/O (directory copy, file deletion, atomic move) and is always called from `DependencySourcesDownloader.downloadSources()`, which is itself a blocking non-suspend function dispatched to `Dispatchers.IO` by its callers.

**Rationale**: Invariant #19 prohibits `runBlocking` in code callable from coroutine contexts. Since ORT's downloader API is blocking and callers already offload to `Dispatchers.IO`, making `normalize()` a plain blocking function is the cleanest resolution. No `runBlocking` wrapper is needed. No `suspend` modifier is needed. The function signature is `fun normalize(rawCasPath: Path, normalizedCasPath: Path, context: NormalizationContext): Path`.

### Decision 7: Ecosystem Detection — Deterministic Priority Algorithm
**Choice**: Ecosystem detection uses a deterministic two-phase scan with a fixed priority order.

**Algorithm:**
1. Scan the work directory **root** for all known manifest files (see manifest table below).
2. Collect the set of ecosystems whose manifests are present at root.
3. If exactly one ecosystem is detected → use that ecosystem.
4. If multiple ecosystems are detected at root → select the highest-priority ecosystem using the fixed order: **JVM > NPM > PYTHON > CARGO > GO**.
5. If no manifests are found at root → scan **one level deep** (immediate subdirectories only) and repeat steps 2–4.
6. If still no manifests are found → ecosystem is **UNKNOWN**.

**Manifest table:**

| Ecosystem | Manifest files |
|-----------|---------------|
| JVM | `pom.xml`, `build.gradle`, `build.gradle.kts`, `settings.gradle`, `settings.gradle.kts`, `build.groovy`, `mvnw`, `gradlew` |
| NPM | `package.json` |
| PYTHON | `setup.py`, `setup.cfg`, `pyproject.toml`, `requirements.txt` |
| CARGO | `Cargo.toml` |
| GO | `go.mod` |

**Rationale**: Depth-first ambiguity (manifests at different depths) is resolved by scanning root first, then one level deep only. Priority order breaks ties when multiple ecosystems coexist at the same depth (e.g., a Gradle project with a `package.json` for frontend tooling). The manifest list is exhaustive for the five supported ecosystems.

### Decision 8: Implementation Phases — Strictly Sequential A→B→C→D→E
**Choice**: Phase A (core infrastructure), Phase B (global steps), Phase C (conditional steps), Phase D (CAS integration + migration), Phase E (integration tests). Each phase depends on the previous completing.

**Rationale**: Reduces merge conflicts, ensures incremental compilation gates pass, and provides clear verification checkpoints. Alternative: all-at-once, which risks large untestable diffs and longer CI feedback cycles.

### Decision 9: Preserve Non-Hoisted JVM `src/` Content
**Choice**: `StructuralReorganizationStep` hoists recognized JVM language roots from `src/main/` and deletes only directories that become empty. Non-hoisted content such as `src/main/resources/` remains in place.

**Rationale**: Removing the entire `src/` tree after hoisting language roots would discard runtime resources and other valid source-set content. Empty-directory cleanup provides the flattened source layout without data loss.

### Decision 10: Prune Packaged JVM Bytecode
**Choice**: `GlobalPruningStep` treats `.jar` files as compiled binary artifacts and removes them alongside `.class` files and native object formats.

**Rationale**: Downloaded source trees should retain source, not packaged bytecode that duplicates dependencies and wastes search context.

## Risks / Trade-offs

| Risk | Mitigation |
|------|-----------|
| Copy cost for normalization (raw → temp work dir) | Accepted trade-off: raw entries are immutable; copy ensures clean derivation without side effects |
| Pipeline version bumps are manual | Documented limitation; future automation can detect step changes and auto-bump |
| Golden-file fixtures become stale | Pin fixture creation to specific pipeline version; regenerate on version bump |
| New ecosystem added later not covered by existing steps | Each step's `appliesTo()` guards applicability; new ecosystems add steps or extend `Ecosystem` enum |
| Large dependency source trees slow down global pruning | Use Lucene-compatible pattern matching; batch directory walks; limit depth where appropriate |

## Migration Plan

1. **Phase A–C**: Build and test steps in isolation; compile gate at end of each phase
2. **Phase D**: Wire pipeline into `DependencySourcesDownloader` as a mandatory constructor parameter; delete old interface; update `SourcesViewService` and `SourcesMcpServer`; update all test call sites
3. **Phase E**: Run full integration test suite against real ORT downloads for NPM, Maven, Gradle, Cargo, Go, Python
4. **Rollback**: Since normalized entries are derived and evictable, rollback is simple — delete normalized CAS entries; next access re-derives from raw using the previous pipeline version

## Open Questions

1. **Copy cost for normalization** — accepted; raw entries are immutable and must remain so
2. **KMP platform suffixing** — deferred alongside cross-artifact dedup
3. **`vendor/` deletion in Go** — accepted per NORMALIZATION.md guidance
4. **Pipeline version bump process** — currently manual; future improvement: auto-detect step changes
