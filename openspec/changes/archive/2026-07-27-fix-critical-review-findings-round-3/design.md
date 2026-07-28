## Context

The review-3 resolution plan (reports/resolution-3.md) identified 47 actionable findings from the faceted review of the View Directory Lifecycle Management code. These span 5 phases: critical compilation blockers (1), logic/correctness fixes (5), spec/documentation updates (10), technical debt items (26), and new invariants (14). The existing `openspec/changes/view-directory-management/` change contains the current implementation that was reviewed; this change applies the fixes identified by that review.

All fixes are independently scoped and bounded — each finding has a clear technical fix defined in the resolution plan. No architectural decisions are required; the work is primarily surgical corrections across existing code, specs, and documentation.

## Goals / Non-Goals

**Goals:**
- Fix integration test compilation to unblock CI
- Restore core functionality: `forceRedownload`, `REDOWNLOAD_SOURCES`, `check()` scope filtering
- Close correctness holes: `CancellationException` propagation, partial view integrity
- Align spec/documentation with actual implementation
- Eliminate 26 tech debt items across performance, concurrency, security, and testing
- Add 14 missing invariants to AGENTS.md

**Non-Goals:**
- No architectural changes or new capabilities beyond what the review prescribes
- No extraction of the `SourcesViewService` God Object (deferred per resolution plan)
- No new features beyond the existing view-directory-lifecycle scope
- No changes to the overall system design or module boundaries

## Decisions

1. **Phase ordering**: Follow the resolution plan's 5-phase ordering (compilation → logic → specs → tech debt → invariants). This minimizes blocking dependencies — compilation must work first before any integration test can validate logic fixes, and spec updates must precede tasks to ensure the task list accurately reflects all required doc changes.

2. **Single change vs. multiple changes**: All 47 fixes live in one change (`fix-critical-review-findings-round-3`). Rationale: the fixes share a common context (review-3), touch overlapping files, and must all be resolved before Phase 1 can begin. Splitting would add coordination overhead without benefit.

3. **Specs as delta specs**: Since the existing capability specs (`openspec/specs/dependency-analysis/spec.md`, etc.) do not have their requirements changing, the specs for this change are ADDED Requirements under the new capability names from the proposal. The spec updates described in the resolution plan (Phase 3) modify files in `openspec/changes/view-directory-management/` — these are documented in the tasks, not in separate delta spec files, as they are bugfix corrections to an existing change's artifacts.

## Risks / Trade-offs

- **Risk**: Touching many files increases the chance of merge conflicts or cascading breakage. → **Mitigation**: Phase ordering ensures compilation fixes are applied first; each fix is independently testable per the resolution plan's verification steps. All fixes are surgical and bounded.
- **Risk**: The deferred God Object (Finding #33) will continue to accumulate methods. → **Mitigation**: Explicitly tracked and documented; extraction will be scheduled as a follow-up after Phase 1 bootstrap.
- **Risk**: Some invariant additions in AGENTS.md may conflict with existing guidelines. → **Mitigation**: Invariants are additive and non-contradictory; review-3 already confirmed they are compatible with the existing project conventions.