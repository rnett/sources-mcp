# Tasks: Scope-Aware `check_dependencies`

- [x] **T1. Confirm Existing Contracts** — Record the current `check()` lookup layering, `ViewCacheKey`/`ViewManifest.scopes` identity, the `getValidCachedView` validity rule, the read-tool validation contract, and the `(all)` rendering convention.

- [x] **T2. Service Changes**
  - [x] **T2.1** Add `scopes: Set<String> = emptySet()` to `StalenessCheck`.
  - [x] **T2.2** Replace the layered short-circuits with the single total-winner rule: gather validity-checked cache candidates and on-disk scan candidates filtered by the scope rule (exact set equality when scoped, all variants when empty), collapse duplicates by `sessionId` (disk manifest authoritative), then select the greatest `(parsed Instant timestamp, sessionId)` — chronological comparison only, never raw string comparison; unparseable timestamps rank as `Instant.EPOCH`; timestamp ties broken by lexicographically greater `sessionId`. No eligible candidate → `viewExists: false`. Delete the cross-scope fallback and both cache-first early returns.
  - [x] **T2.3** Empty-scope lookups use the identical total-winner rule over every scope variant (no separate "newest in cache, then disk" path).
  - [x] **T2.4** Populate `scopes` from the matched manifest on all paths.
  - [x] **T2.5** Unit tests, including: (i) newer on-disk view beats an older cached view for the same scope set (scoped and empty-scope); (ii) multiple same-scope on-disk generations → greatest parsed timestamp wins; (iii) equal timestamps → lexicographically greater `sessionId` wins, stable across repeated calls; (iv) mixed-precision timestamps compare chronologically; (v) a check leaves the cache unpopulated.
  - [x] **T2.6** Service-side cancellation carve-out: in `check()`, replace the unconditional `runCatching { computeDepHash(...) }.getOrNull()` swallow with a catch that rethrows `CancellationException` first and maps every other failure to the existing empty-hash non-error `StalenessCheck` (invariant #25). Contract: a `CancellationException` originating during service-side hash computation reaches the caller unchanged; ordinary hash failures remain the specified non-error empty-hash result.
  - [x] **T2.7** Cancellation unit tests distinguishing the two paths: (i) **failing-first** — `computeDepHash` throws `CancellationException` → `check()` rethrows it unchanged (fails before T2.6, passes after); (ii) **success/regression** — `computeDepHash` throws `IOException` → `check()` returns the empty-hash non-error result (passes before and after T2.6, guarding the preserved soft-fail semantics).

- [x] **T3. Tool Changes**
  - [x] **T3.1** Shared `validateProjectRoot` helper (extracted from `ReadSourcesTools`) used by `SyncCheckTools` with exact ordered messages.
  - [x] **T3.2** Rethrow `CancellationException` before the generic catch (boundary guard for cancellation reaching the tool layer; the service-side carve-out is T2.6).
  - [x] **T3.3** Render the `scopes` line (`(all)`/`N/A` conventions).
  - [x] **T3.4** Rewrite the tool description + schema `scopes` description.

- [x] **T4. Docs/Skill**
  - [x] **T4.1** Run `:updateToolsList` (mandated; note it is currently a placeholder no-op).
  - [x] **T4.2** Update `docs/tools/two-tool-workflow.md`.
  - [x] **T4.3** Extend `src/main/skills/read-dependency-sources/SKILL.md` with a scoped freshness-check section.

- [x] **T5. Integration Tests**
  - [x] **T5.1** Service-level scoped scenarios, including cross-layer recency (newer on-disk generation beats an older cached entry) and both cancellation paths (rethrow vs empty-hash).
  - [x] **T5.2** Protocol call with `scopes`.
  - [x] **T5.3** Update existing assertions for the new rendered field (invariant #26).

- [x] **T6. Final Gate**
  - [x] **T6.1** Run `./gradlew test integrationTest`.
  - [x] **T6.2** Run `openspec validate 2026-08-03-scope-aware-check-dependencies --strict`.
  - [x] **T6.3** Mark `roadmap.md` Phase 3 item 3 complete.
