# Scope-Aware `check_dependencies`

## Why

`check_dependencies(projectRoot, scopes?)` is the cheap read-only companion to `sync_dependencies`: it answers "does a view for this project with exactly this scope selection exist, and is it fresh?" without running ORT analysis or downloading sources. Today the check is scope-unaware: a single most-recent view is examined regardless of which filters were requested at sync time. This makes it impossible for an agent to ask "is my `devDependencies`-scoped view up to date?" and get a meaningful answer, because the all-scopes view shadows every scoped variant.

This change makes the check truly scope-aware at the **view-selection** level: the caller supplies an exact scope set and the tool returns the view synced under that exact scope-set identity — not a neighboring/all-scopes variant. It intentionally does **not** re-filter individual dependencies at check time (no re-analysis), does **not** introduce wildcard/glob scope values, and does **not** change how `depHash` is computed (it stays scope-independent — the hash of ALL declaration files).

## What Changes

- `check_dependencies` gains an optional `scopes` array that selects which synced view is checked (exact scope-set identity, order-insensitive, case-sensitive set equality).
- The service selects views by exact `(projectRoot, scopes)` identity; empty/omitted scopes select the newest view regardless of scope variant.
- The result renders a new `scopes` field reflecting the matched view's stored scopes (`(all)` for an unscoped view, `N/A` when no view matched).
- A shared `validateProjectRoot` helper is extracted from `ReadSourcesTools` so the check validates `projectRoot` with the identical ordered contract as `read_dependency_sources`.
- `CancellationException` propagates unchanged through service and tool (rethrown at the service hash-computation site before failure mapping, and before the tool's generic error catch); error messages stay path-free (invariant #24).

The check remains lightweight: it only hashes declaration files and reads manifests. No ORT analysis, no downloads, no cache population. The check does not modify `sync_dependencies`, `search_sources`, the roadmap refresh, or any Phase 4/5/6 items.

## Out of Scope

- No dependency-level re-filtering at check time.
- No wildcard/glob scope values.
- No change to `depHash` computation.
- No implementation of `sync_dependencies`, `search_sources`, roadmap-refresh, or Phase 4/5/6 items.
- No modification of the in-memory cache by a `check` call.

## Modified Capabilities

None. This is a greenfield delta against the `dependency-analysis` capability.

> **Pre-existing spec debt (out of scope):** the archived `2026-07-26-view-directory-management` change carries an **unsynced** `sync-check-tools` delta that partially describes this `check_dependencies` behavior. That delta was never synced to main specs and is inconsistent with the scope-exact design here. We do not touch it in this change; reconciling that debt is a separate follow-up.

## Impact

- `SourcesViewService.kt` — scope-aware view selection + `StalenessCheck.scopes`.
- `ViewModels.kt` — `StalenessCheck` gains `scopes: Set<String> = emptySet()`.
- `SyncCheckTools.kt` — tool implementation + description + schema.
- `ReadSourcesTools.kt` — `validateProjectRoot` helper extraction (no behavior change).
- Tests — service unit tests + 2 integration test files (invariant #26).
- `docs/tools/two-tool-workflow.md` — updated check docs.
- `src/main/skills/read-dependency-sources/SKILL.md` — scoped freshness-check section.
- `roadmap.md` — Phase 3 item 3 status.
