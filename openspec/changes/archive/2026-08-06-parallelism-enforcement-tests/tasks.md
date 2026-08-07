# Tasks: Parallelism Enforcement Tests

- [x] **Phase 1. OpenSpec scaffolding**
  - [x] **1.1** Create change directory `openspec/changes/2026-08-06-parallelism-enforcement-tests/` with `.openspec.yaml` (schema: spec-driven, created date, type: enhancement, capabilities: [source-downloading]; no `cas-garbage-collection` because `ContentDedupCalculator.kt` is not collocated under a `cas/*` package).
  - [x] **1.2** Author `proposal.md` (`## Why`, `## What Changes`, `## Out of Scope`, `## Modified Capabilities`, `## Impact`).
  - [x] **1.3** Author `design.md` (Scope & Design Intent, Capability Delta Target, Decisions 1-3).
  - [x] **1.4** Author spec delta(s) — `specs/source-downloading/spec.md` with the four ADDED requirements (Bounded Download Concurrency, Bounded Materialize Concurrency, Parallelism Configuration Wiring, Bounded Dedup Hashing Concurrency) and their six WHEN/THEN scenarios.

- [x] **Phase 2. Testability seam**
  - [x] **2.1** Add a `parallelism: Int = resolveParallelism()` constructor parameter and extract `internal fun resolveParallelism(env: Map<String, String> = System.getenv()): Int` (parse Int -> coerce >=1; missing/non-int -> availableProcessors() coerced >=1) in `src/main/kotlin/dev/rnett/sources/mcp/SourcesViewService.kt`; no change to the `chunked(parallelism.coerceAtLeast(1))` logic.

- [x] **Phase 3. Coverage gaps**
  - [x] **3.1** Enhance `src/test/kotlin/dev/rnett/sources/mcp/SourcesViewServiceConcurrencyTest.kt`: wrap download via the injected downloader and materialize via the `materializeFn` interceptor; each wrapper increments an `AtomicInteger` in-flight counter, records `maxConcurrent` via `updateAndGet`, suspends `delay(50ms)` while in-flight (try/finally decrement), then delegates; with 10 packages / parallelism 2 assert `downloadMax <= 2` and `materializeMax <= 2` measured separately; keep the existing scenario as regression; remove reflection in favor of constructor injection. The counted operation must suspend via delay while in-flight; assert peak <= limit AND peak > 1 (overlap proof); the test must fail if the chunking/limiter is removed.
  - [x] **3.2** Add `src/test/kotlin/dev/rnett/sources/mcp/SourcesViewServiceParallelismConfigTest.kt`: `resolveParallelism` unit tests via an injected env map — valid int, missing, non-int, zero -> 1, negative -> 1, large value.
  - [x] **3.3** Add `src/test/kotlin/dev/rnett/sources/mcp/ContentDedupCalculatorConcurrencyTest.kt`: set the `calculator.hashFn` interceptor that increments an `AtomicInteger` in-flight counter, records max via `updateAndGet`, suspends `delay(50ms)` while in-flight (try/finally decrement) then delegates to the original; drive with >8 files (e.g., 16 temp files in a temp CAS dir) so at least two chunks; assert `peak <= 8` AND `peak > 1` for both `walkCasTree` and `processPlatformFiles` paths; the test must fail if the chunking is removed.

- [x] **Phase 4. Docs/invariant alignment**
  - [x] **4.1** Note in the proposal that Invariant #14 prose is clarified to include `chunked(N)` + per-chunk join as compliant when behaviorally asserted; do not edit anything under `openspec/changes/archive/`.

- [x] **Phase 5. Verification**
  - [x] **5.1** Run `./gradlew test integrationTest` (both, per AGENTS.md).
  - [x] **5.2** Run `openspec validate 2026-08-06-parallelism-enforcement-tests --strict`.

- [x] **Phase 6. Roadmap closure**
  - [x] **6.1** Update `roadmap.md` Phase 5 item 2 (lines 175-176) to `**COMPLETE** — The `2026-08-06-parallelism-enforcement-tests` change` (mirroring Phase 5 item 1 formatting), and update the `Recommended Next OpenSpec Proposal` paragraph if it lists this item as outstanding.
