# cas-garbage-collection Specification

## Purpose
TBD - created by archiving change add-cas-garbage-collection. Update Purpose after archive.
## Requirements
### Requirement: Reclaim unreferenced CAS entries

The system SHALL periodically scan view manifests and delete CAS child entries that are not referenced by any manifest and are older than the configured minimum age, up to a bounded number of deletions per cycle. A child directory of the CAS directory is a deletion candidate when its name is not in the referenced set collected from all readable view manifests and its last-modified time is at or before `now - minEntryAge`; temp classification does not affect candidacy — it selects only the deletion branch (temp directories are deleted directly, other entries under the per-key lock protocol). The referenced set is collected from all readable view manifests, where each manifest `casKey` contributes the first path segment of its normalized resolution against the CAS directory. Raw (non-normalized) CAS entries are eligible under the same rule as any unreferenced entry. The number of deletions per cycle SHALL be capped (default 200), counting deletions across the regular and temp branches together; temp-directory deletions consume the same cap and have no separate cap.

#### Scenario: Unreferenced aged entry is deleted

- **WHEN** a CAS entry is not referenced by any view manifest and is older than the minimum age
- **THEN** the entry is deleted and the cycle reports it as deleted

#### Scenario: Referenced entry is retained

- **WHEN** a CAS entry is referenced by at least one view manifest in the supported format (casDir-relative `casKey`, including single-segment flat keys) regardless of its age
- **THEN** the entry is never deleted and remains resolvable while at least one manifest in the supported format references it

#### Scenario: Unreferenced young entry is retained

- **WHEN** a CAS entry is not referenced by any manifest but is younger than the minimum age
- **THEN** the entry is retained until it reaches the minimum age (churn protection)

#### Scenario: Raw entries are reclaimed under the same rule

- **WHEN** a raw CAS entry is unreferenced and older than the minimum age
- **THEN** it is reclaimed like any other unreferenced entry, and the cost of a later re-download is accepted

#### Scenario: Deletions per cycle are bounded

- **WHEN** more candidates than the per-cycle cap are eligible for deletion
- **THEN** at most the configured cap deletions are performed in that cycle across the regular and temp branches together, and the remainder are deferred to later cycles

#### Scenario: Temp deletions consume the shared per-cycle cap

- **WHEN** aged orphaned temp directories and aged unreferenced regular entries together exceed the per-cycle cap
- **THEN** total deletions (regular plus temp) do not exceed the cap, the remainder are deferred to later cycles, and the cycle counters report candidates, per-branch deletions, and deferrals consistently

### Requirement: Protect live and in-flight views during collection

The system SHALL run garbage collection only while holding the CAS GC barrier and SHALL hold that barrier across the entire scan-and-sweep. View synchronization SHALL hold the barrier across its CAS-active phase (download-and-link through the `manifest.json` write) regardless of the process-local collection configuration, because collection may run in another process sharing the same CAS; this ensures that while GC holds the barrier there are no half-built views, no downloads in flight, and the manifests on disk are the complete current reference set. The barrier hold SHALL survive unsuccessful same-JVM acquisition attempts: lock channels are managed so that a failed attempt cannot release a lock held by another thread. If any view manifest cannot be read or parsed, exceeds the size cap (default 10 MiB, constructor-injectable), or contains a casKey that cannot be classified as a path inside the CAS directory, the entire GC cycle SHALL abort and delete nothing. Views whose manifests are in the supported format — casDir-relative `casKey` values, including single-segment flat keys — SHALL continue resolving after a GC cycle runs. Manifests written before this change that store only a leaf name are protected exactly when the referenced entry is flat (leaf name equals the CAS child name); a legacy leaf-only manifest that references a nested CAS entry is an unsupported pre-bootstrap on-disk shape, and the system does not guarantee retention for entries referenced only by such manifests.

#### Scenario: GC runs only while holding the barrier

- **WHEN** garbage collection starts
- **THEN** it acquires the barrier for a single non-blocking attempt and, if it cannot acquire it, skips the cycle without deleting anything

#### Scenario: Sync holds the barrier across its CAS-active phase

- **WHEN** a view synchronization runs
- **THEN** it holds the barrier around download-and-link through the manifest write regardless of the process-local collection configuration, so an in-flight view's entries are protected from collection even if collection is disabled locally but enabled in another process sharing the same CAS

#### Scenario: Mixed enabled/disabled processes remain safe

- **WHEN** a process with collection disabled holds the barrier inside its sync CAS-active phase while an aged, unreferenced-by-any-manifest entry exists on disk, and a process with collection enabled starts a GC cycle
- **THEN** the enabled process's single non-blocking barrier attempt fails, its cycle reports `SKIPPED_BARRIER` and deletes nothing, and the in-flight entry survives so the disabled process's view commits

#### Scenario: A failed same-JVM barrier attempt does not release the held barrier

- **WHEN** one thread holds the barrier and a second same-JVM non-blocking attempt runs to completion and fails
- **THEN** an independent process still cannot acquire the barrier until the holder releases it, proving the holder's lock survives the losing attempt

#### Scenario: Unreadable manifest aborts the cycle

- **WHEN** any view manifest cannot be parsed or exceeds the size cap during reference collection
- **THEN** the cycle aborts, deletes nothing, and logs a warning

#### Scenario: Traversal manifest key aborts the cycle

- **WHEN** a view manifest contains a casKey that is exactly `..` or that normalizes to a path outside the CAS directory
- **THEN** the entire cycle aborts and deletes nothing, and a warning is logged

#### Scenario: Unclassifiable manifest key aborts the cycle

- **WHEN** a view manifest contains a blank or otherwise unresolvable casKey
- **THEN** the entire cycle aborts and deletes nothing

#### Scenario: Nested or edge-character manifest key protects its CAS child

- **WHEN** a view manifest contains a multi-segment or edge-character casKey that normalizes to a path inside the CAS directory
- **THEN** the first path segment of its normalized form is added to the referenced set, so the corresponding CAS child is retained

#### Scenario: Existing views keep resolving after GC

- **WHEN** a GC cycle completes and a client later resolves a view whose manifest is in the supported format and whose entries were referenced
- **THEN** the view still resolves because its referenced entries were never deleted

#### Scenario: Legacy leaf-only manifest referencing a nested entry is unsupported

- **WHEN** a manifest written before this change stores only a leaf name that does not identify the true top-level CAS child of a nested entry
- **THEN** the retention guarantee does not apply to that entry, and the view may stop resolving until re-synced (unsupported pre-bootstrap on-disk shape; recovery is re-download under current flat keys)

#### Scenario: Manifest-less view dirs do not protect entries

- **WHEN** a view directory exists without a readable `manifest.json` (e.g., left by a cancelled or crashed sync) and the CAS entries its junctions point at are referenced by no other manifest and are older than the minimum age
- **THEN** the directory contributes no references and the entries are reclaimable; retention is guaranteed by manifests only, never by junctions on disk

### Requirement: Clean up orphaned temporary directories
The system SHALL delete orphaned temporary extraction directories that are older than the minimum age. A directory is classified as a temp directory by a full match of its name against two anchored UUID patterns — the legacy normalization form `^_tmp_<UUID>_.+$` and the unified form `^.+_tmp_<UUID>[0-9A-Za-z]*$` (`<UUID>` = `[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}`; the trailing `[0-9A-Za-z]*` absorbs the suffix `Files.createTempDirectory` appends) — which are provably disjoint from every key producible by `getCasKey`/`getNormalizedCasKey` (which sanitize every foreign-derived component, so no producible key contains a path separator or any character outside `[A-Za-z0-9_-]`), so no substring matching on `_tmp_` is used. Both naming forms are reclaimable once aged. A directory referenced by any view manifest in the supported format (casDir-relative `casKey`, including single-segment flat keys) is never deleted regardless of classification. Normalization temp directories created during downloads SHALL carry the normalized CAS key prefix in the form `<normalizedCasKey>_tmp_<uuid>` so they are uniformly identifiable. Under barrier quiescence any surviving temp directory is orphaned, so it can be deleted safely without per-key locks. Temp-directory deletions consume the same per-cycle deletion cap as regular entries; there is no separate cap for temp directories.

#### Scenario: Aged temp directory is deleted

- **WHEN** a directory's full name matches an anchored temp pattern (legacy `_tmp_<uuid>_*` or unified `<key>_tmp_<uuid><suffix>`) and it is older than the minimum age
- **THEN** it is deleted and reported as a temp-directory deletion

#### Scenario: Legacy normalization temp directories remain reclaimable

- **WHEN** a legacy normalization temp directory named `_tmp_<uuid>_*` is older than the minimum age
- **THEN** it is still deleted and reported as a temp-directory deletion

#### Scenario: Fresh temp directory is retained

- **WHEN** a temp directory is younger than the minimum age
- **THEN** it is retained

#### Scenario: A referenced entry whose generated key contains `_tmp_` is retained

- **WHEN** a live manifest references an entry whose actually generated key contains `_tmp_` (e.g. `norm-v1-purl-pkg_npm_tmp_1_0_0`) and the entry is aged
- **THEN** it is retained and never deleted regardless of the `_tmp_`-containing name

#### Scenario: A `_tmp_`-containing name matching no temp pattern is evaluated only under the normal rule

- **WHEN** a CAS child directory's name contains `_tmp_` but matches no anchored temp pattern
- **THEN** it is evaluated only under the normal eligibility rule (unreferenced and aged) and is not swept by the temp branch

#### Scenario: Temp directories carry the CAS key prefix

- **WHEN** a download creates a normalization temp directory
- **THEN** its name is `<normalizedCasKey>_tmp_<uuid><random suffix>` so the `_tmp_` marker and CAS key prefix are present (the suffix comes from `Files.createTempDirectory`)

#### Scenario: Orphaned normalization work directories are reclaimed by the normal rule

- **WHEN** an orphaned `.normalization-backup-*` or `.monorepo-isolation-*` directory — a direct child of the CAS directory created during normalization and left behind by a crashed run — is older than the minimum age
- **THEN** it matches no anchored temp pattern and is reclaimed under the normal eligibility rule through the per-key-lock branch, counted as a regular entry deletion rather than a temp-directory deletion

### Requirement: Schedule and configure collection

The system SHALL run garbage collection after view directory cleanup in each cleanup cycle, using the existing cleanup cadence. The flag `SOURCES_CAS_GC_ENABLED` (default `true`) gates ONLY the collector: when disabled, the collector reports `DISABLED` before any barrier or CAS access and deletes nothing; the sync-side barrier is unconditional and unaffected. The flag is process-local: it disables collection only in the process that reads it, and another process sharing the same working directory (CAS) may still acquire the barrier and collect; deletion is globally disabled only when every process sharing the CAS runs with collection disabled or is otherwise externally coordinated. The env vars are read exactly once, at collector construction, via parse helpers. The flag accepts `true`/`false` case-insensitively after trimming; any other value (missing, blank, typo) falls back to the default `true` with a warning. `SOURCES_CAS_GC_MIN_AGE_HOURS` (default `24`) is the minimum entry age, parsed via `toLongOrNull()` after trimming and valid in the range `1..8760` hours inclusive; any unparseable or out-of-range value (non-numeric, overflow/null, zero, negative, above 8760) falls back to the default `24` with a warning. When the barrier is busy, GC SHALL yield and skip the cycle.

#### Scenario: GC runs after view cleanup each cycle

- **WHEN** a cleanup cycle completes view directory deletion
- **THEN** garbage collection runs afterward within the same cycle

#### Scenario: GC is disabled via environment

- **WHEN** `SOURCES_CAS_GC_ENABLED` is set to `false`
- **THEN** the collector reports `DISABLED` and deletes nothing, and the sync-side barrier remains active

#### Scenario: Disabling collection is process-scoped

- **WHEN** `SOURCES_CAS_GC_ENABLED` is `false` in one process that shares the CAS with another process whose flag is `true`
- **THEN** the disabled process's collector reports `DISABLED` and deletes nothing, while the enabled process may still acquire the barrier and collect; deletion is globally disabled only when all participating processes disable collection

#### Scenario: Minimum age is configurable

- **WHEN** `SOURCES_CAS_GC_MIN_AGE_HOURS` is set to a valid value in the range `1..8760`
- **THEN** that value is used as the minimum entry age (default 24 hours)

#### Scenario: Malformed boolean falls back to enabled

- **WHEN** `SOURCES_CAS_GC_ENABLED` is set to a malformed value (e.g. `yes`)
- **THEN** it falls back to the default `true` (collection enabled) and a warning is logged

#### Scenario: Malformed numeric falls back to the default age

- **WHEN** `SOURCES_CAS_GC_MIN_AGE_HOURS` is set to a non-numeric value (e.g. `abc`)
- **THEN** it falls back to the default 24 hours with a warning

#### Scenario: Negative or zero age falls back to the default

- **WHEN** `SOURCES_CAS_GC_MIN_AGE_HOURS` is set to zero or a negative value
- **THEN** it falls back to the default 24 hours with a warning

#### Scenario: Overflow or out-of-range age falls back to the default

- **WHEN** `SOURCES_CAS_GC_MIN_AGE_HOURS` is set to an overflowing or out-of-range value (e.g. `99999999999999999999999999`, `8761`)
- **THEN** it falls back to the default 24 hours with a warning

#### Scenario: GC yields when the barrier is busy

- **WHEN** a GC cycle cannot acquire the barrier because a sync holds it
- **THEN** GC skips the cycle and reports `SKIPPED_BARRIER` without deleting anything

### Requirement: Contain failures and sanitize errors

The system SHALL contain GC failures so that a failed GC cycle does not affect view cleanup or server health. Per-entry deletion errors SHALL be logged and the entry retried on a later cycle. Per-entry containment covers the candidate's entire per-key protocol — its own lock acquisition and the deletion itself: a non-contention failure of a candidate's own entry-lock acquisition is a per-entry failure, handled identically to a deletion failure (warned, counted as failed, sweep continues), and never maps to `SKIPPED_BARRIER`, which belongs only to the barrier's own acquisition; failures outside per-entry containment escape the collector to the scheduling loop's containment. All `CancellationException`s encountered during GC SHALL be rethrown. Every barrier-acquisition failure that can reach an MCP client — the generated timeout, lock-directory creation, channel open, or lock-attempt (`tryLock()`) failure — SHALL be represented as `LockAcquisitionException` and SHALL be sanitized to a fixed message that contains no absolute filesystem paths; the original exception SHALL be logged server-side only. Lock acquisition is structurally separated from block execution: exceptions thrown by a locked block — including a nested `LockAcquisitionException` originating from a lock acquisition inside the block — pass through unchanged and are never retried or sanitized, because retry and sanitization apply only to failures of the current lock's own acquisition, and sync-side sanitization applies only at the barrier's acquisition call.

#### Scenario: Per-entry deletion failure is contained

- **WHEN** deleting a specific candidate fails with an IOException
- **THEN** the failure is logged as a warning, counted as failed, and the remaining candidates are still processed

#### Scenario: Entry-lock acquisition failure is contained per entry

- **WHEN** acquiring a sweep candidate's per-key lock fails with a non-contention acquisition failure — a `LockAcquisitionException` from that entry's own lock acquisition
- **THEN** the failure is logged as a warning and counted as failed (`failedDeletions`), the sweep continues processing the remaining candidates in the same cycle, and the failure is neither reported as `SKIPPED_BARRIER` nor terminates the cycle
#### Scenario: Failed GC cycle does not affect view cleanup

- **WHEN** a GC step throws
- **THEN** the error is contained and the cleanup loop continues without affecting view cleanup or server health

#### Scenario: Cancellation is rethrown

- **WHEN** the coroutine running GC is cancelled during collection or sweep
- **THEN** the cancellation propagates rather than being swallowed

#### Scenario: Client-visible errors carry no absolute paths

- **WHEN** any barrier-acquisition failure (a generated timeout, lock-directory creation, channel open, or lock-attempt failure) is surfaced to a client
- **THEN** it is sanitized to a fixed message containing no absolute filesystem paths, and the original cause is logged server-side only

#### Scenario: Lock-attempt failure is sanitized like every other acquisition failure

- **WHEN** the barrier lock attempt (`tryLock()`) fails with an `IOException` that is not a contention signal
- **THEN** the client sees the same fixed sanitized message with no cause chain and no absolute filesystem path, and the original exception is logged server-side only

#### Scenario: Lock exceptions originating in a locked block are neither retried nor sanitized

- **WHEN** a locked block throws a `LockAcquisitionException` that originated from a nested lock acquisition inside that block — e.g. a per-key lock failure inside a sync's CAS-active phase, or a raw-key lock failure inside the downloader's normalized-key block
- **THEN** the block has executed exactly once and the exception propagates unchanged: it is not retried by the outer lock's retry/timeout policy and it is not sanitized by the barrier boundary, because retry and sanitization apply only to failures of the current lock's own acquisition

#### Scenario: GC skips a cycle when its single barrier attempt fails

- **WHEN** garbage collection's single non-blocking barrier acquisition throws an acquisition error
- **THEN** the cycle is skipped with nothing deleted, the cause is logged as a warning, and the cycle reports `SKIPPED_BARRIER`

### Requirement: Manifest casKey Safety

The system SHALL ensure that child-name references within view manifests do not allow traversal outside the CAS directory or use unsafe path prefixes.

#### Scenario: UNC prefix rejection

- **WHEN** `dependencies[].casKey` starts with `\\` or `//`
- **THEN** `referencedChildName` returns null $\to$ `collectUnderBarrier` returns ABORTED_MANIFEST, deletes nothing (candidates survive); no `Path.of` or `resolve` is constructed from the raw string before validation.

#### Scenario: Traversal escaping the CAS root

- **WHEN** `dependencies[].casKey` contains a `..` segment whose normalization escapes the CAS root (resolves outside CAS, to an absolute path, or to UNC)
- **THEN** the cycle aborts (ABORTED_MANIFEST) and nothing is deleted.

#### Scenario: Inside-CAS normalization accepted

- **WHEN** `dependencies[].casKey` like `a/../b` normalizes to a path still inside the CAS root
- **THEN** the entry is accepted/protected (non-regression, per `CasGarbageCollector.kt:259` and `CasGarbageCollectorTest.kt:95,99,107`).

#### Scenario: Raw string validation

- **SHALL** validate the raw `casKey` string before any `Path.of` or `resolve` construction.

#### Scenario: Manifest byte-size boundary

- **WHEN** serialized manifest size exceeds 10 MiB
- **THEN** the cycle aborts and nothing is deleted.

#### Scenario: Schema-invalid manifests abort the cycle

- **WHEN** the manifest is unclassifiable (wrong shape, missing required fields, wrong types)
- **THEN** the whole GC cycle aborts and nothing is deleted (fail-closed, per synced `openspec/specs/cas-garbage-collection/spec.md:42,69,74`).

