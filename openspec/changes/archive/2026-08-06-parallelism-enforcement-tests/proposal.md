# Parallelism Enforcement Tests

## Why

Roadmap Phase 5 item 2 ("Parallelism enforcement tests") requires verifying that the configurable parallelism limit is actually honored (Semaphore or `flatMapMerge` enforcement) as per Invariant #14 / Finding #25. The item is substantively implemented already — archived task 4.24 added `SourcesViewServiceConcurrencyTest.testParallelismLimitIsEnforced` — so this change closes the remaining gaps: the materialize-phase limit is not tested in isolation (the existing test counts downloads only), `ContentDedupCalculator`'s `DEFAULT_PARALLELISM = 8` SHA-256 hashing limit has no behavioral test, the `SOURCES_VIEW_PARALLELISM` env-var wiring is untested and tests override the `parallelism` field via reflection (fragile to rename/obfuscation and bypasses the construction path), and Invariant #14's mechanism wording does not yet accept `chunked(N)` + per-chunk `awaitAll()` as compliant when the maximum concurrency is behaviorally asserted.

## What Changes

- Adds 4 SHALL requirements with 6 WHEN/THEN scenarios to the `source-downloading` capability: bounded download concurrency, bounded materialize concurrency (measured independently of downloads), parallelism configuration wiring (`SOURCES_VIEW_PARALLELISM` resolution), and bounded dedup hashing concurrency (`ContentDedupCalculator.DEFAULT_PARALLELISM = 8`).
- Adds behavioral concurrency tests: materialize-phase peak concurrency measured separately from downloads in `SourcesViewServiceConcurrencyTest`; a new `ContentDedupCalculatorConcurrencyTest` for the dedup hashing limit; and a new `SourcesViewServiceParallelismConfigTest` for env-var resolution.
- Refactors parallelism to constructor injection: `SourcesViewService` gains a `parallelism: Int = resolveParallelism()` constructor parameter and an extracted `internal fun resolveParallelism(env: Map<String, String> = System.getenv()): Int` (if env contains the key and the value parses as an `Int` -> coerced to at least 1, else `Runtime.getRuntime().availableProcessors()` coerced to at least 1); adds a new defaulted `parallelism` parameter to the public constructor (source-compatible for existing Kotlin call sites; no behavioral change), with production callers unchanged via the default.
- Clarifies Invariant #14 prose in the spec to accept `chunked(N)` + per-chunk `awaitAll()` as compliant enforcement when the maximum concurrency is behaviorally asserted.
- Adds the materialize observation seam: `internal var materializeFn: suspend (ArtifactLinkPlan, Path) -> Unit` in `SourcesViewService`, defaulting to the renamed private `materializeArtifactInternal` (body unchanged); the materialize loop calls `materializeFn(plan, sourcesDir)` instead of the private method directly. `ContentDedupCalculator` gains an `internal var hashFn: suspend (Path) -> String` observation hook for dedup hashing (both walk sites delegate to it). No public API change; chunked logic unchanged.
- Marks `roadmap.md` Phase 5 item 2 as `**COMPLETE** — The `2026-08-06-parallelism-enforcement-tests` change` at implementation closeout (task Phase 6), mirroring Phase 5 item 1's formatting; updates the `Recommended Next OpenSpec Proposal` paragraph if it lists this item as outstanding.

## Out of Scope

- No refactoring of production to `Semaphore`/`flatMapMerge`; the existing `chunked(parallelism.coerceAtLeast(1)).flatMap { chunk -> chunk.map { async }.awaitAll() }` mechanism is retained (Decision 1).
- `ContentDedupCalculator` parallelism is not made user-configurable; `DEFAULT_PARALLELISM = 8` stays an internal tuning constant (Decision 2).
- Other roadmap items, other invariants, perf tuning, and any doc-wide invariant rewrite.
- No modification of any archived change under `openspec/changes/archive/`.

## Modified Capabilities

- `source-downloading`: 4 new requirements — "Bounded Download Concurrency", "Bounded Materialize Concurrency", "Parallelism Configuration Wiring", and "Bounded Dedup Hashing Concurrency". These are ADDED requirements only; nothing existing is modified.

## Impact

- `openspec/changes/2026-08-06-parallelism-enforcement-tests/`: `.openspec.yaml`, `proposal.md`, `design.md`, `tasks.md`, and `specs/source-downloading/spec.md` (delta).
- `src/main/kotlin/dev/rnett/sources/mcp/SourcesViewService.kt`: constructor parameter `parallelism: Int = resolveParallelism()`, extracted `internal fun resolveParallelism(env: Map<String, String> = System.getenv()): Int`, and the `materializeFn` observation hook (private materialize renamed `materializeArtifactInternal`; materialize loop calls `materializeFn(plan, sourcesDir)`); no change to the chunked execution logic. Adds a new defaulted `parallelism` parameter to the public constructor (source-compatible for existing Kotlin call sites; no behavioral change); all existing call sites compile unchanged via the default (Invariant #26). The `materializeFn` hook is `internal` and does not change the public API.
- `src/main/kotlin/dev/rnett/sources/mcp/ContentDedupCalculator.kt`: adds `internal var hashFn: suspend (Path) -> String` (default = `withContext(Dispatchers.IO) { sha256Hex(file) }`); `walkCasTree` and `processPlatformFiles` call `hashFn`; `DEFAULT_PARALLELISM` and chunked logic unchanged; no public API change.
- `src/test/kotlin/dev/rnett/sources/mcp/SourcesViewServiceConcurrencyTest.kt`: enhanced — separate download/materialize peak counting, reflection removed; the existing parallelism-limit scenario is kept as a regression.
- `src/test/kotlin/dev/rnett/sources/mcp/ContentDedupCalculatorConcurrencyTest.kt`: new — dedup hashing limit test (maxConcurrent <= 8).
- `src/test/kotlin/dev/rnett/sources/mcp/SourcesViewServiceParallelismConfigTest.kt`: new — resolver tests (valid int, missing, non-int, zero/negative -> 1, large value).
- `roadmap.md`: Phase 5 item 2 status line marked `**COMPLETE** — The `2026-08-06-parallelism-enforcement-tests` change` at implementation closeout (task Phase 6); `Recommended Next OpenSpec Proposal` paragraph updated if it lists this item as outstanding.
