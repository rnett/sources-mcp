---
sessionId: session-260726-172822-10gq
---

# Requirements

### Overview & Goals

Fix the remaining actionable issues from review round #3 (Phase 0 on the roadmap) to unblock all further development. The fixes are organized into five categories from the roadmap, though many findings from the original review have already been addressed in the committed view-directory-lifecycle implementation (`110f49f`).

### Scope

**In Scope:**
- Resolve remaining logic/correctness issues not fully addressed in the code
- Update spec and design documents to match actual implementation
- Address remaining tech debt items (bounded caches, error message sanitization, etc.)
- Add missing invariants to AGENTS.md (if any)

**Out of Scope:**
- Phase 1+ items (server bootstrap, normalization pipeline, search tools)
- God object extraction (Finding #33 — deliberately deferred per review)
- Architecture changes not directly required by review findings

### Categories (from roadmap)

 Category | Count | Description |
----------|-------|-------------|
 **Critical** (1) | Already ✅ Fixed | Integration test compilation failure |
 **Logic/Correctness** (5) | Mostly ✅ in code; need validation | `forceRedownload`, cache eviction, scope filtering, `CancellationException`, partial views |
 **Spec/Doc Updates** (10) | Needs work | Update specs to match SyncMode enum, casKey format, scope suffix-matching, cleanup config, etc. |
 **Tech Debt** (26) | Partially done | Bounded caches, error sanitization, `runBlocking` in utility code, `createDirectories()` side effects, manifest DoS bounds, unbounded coroutine objects, missing tests |
 **Invariants** (14) | ✅ Already in AGENTS.md | #18–#32 added in the implementation commit |

# Technical Design

### Current Implementation

The view-directory-lifecycle implementation (`110f49f`) added `SourcesViewService`, `ViewCleanupService`, `SyncCheckTools`, `ViewModels`, and supporting classes. A thorough review (review-3.md) found 48 items, many already addressed in the code. The remaining work splits into:

1. **Code fixes** — small targeted changes to bring the implementation fully in line with the review recommendations
2. **Spec/documentation updates** — update openspec documents to match actual implementation
3. **Tech debt** — caches, error messages, robustness guards

### Key Decisions

1. **No MCP protocol-level integration test for now** — Finding #23 recommends one but the server wiring from Phase 1 is a prerequisite. Defer to Phase 1.
2. **`FileLockManager.runBlocking` stays** — The call site is wrapped with `withContext(Dispatchers.IO)`, making the `runBlocking` effectively harmless per Invariant #21. The function is explicitly documented for non-coroutine callers. This is acceptable.
3. **Spec docs are updated inline** — Rather than creating a separate "spec update" change, fix each spec document in the same pass as the code changes that affect it.

### Proposed Changes

#### 1. Logic/Correctness — Verify and finalize

- **`forceRedownload`** (Finding #2): Already fixed in `DependencySourcesDownloader.kt:50-53` — double-check inside lock checks `forceRedownload` and deletes before re-downloading. Verified.
- **Cache eviction for REDOWNLOAD_SOURCES** (Finding #3): Already fixed in `SourcesViewService.kt:85-88` — only evicts for `REFRESH_ANALYSIS` and `FULL_REFRESH`. Verified.
- **`check()` scope filtering** (Finding #5): Already fixed — `check()` accepts `scopes` parameter (line 258) with O(1) cache-key lookup when scopes are specified (line 266-282). Verified.
- **`CancellationException` propagation** (Finding #15): Already fixed in `SourcesViewService.kt:235-236`. Verified.
- **Failed dependencies in manifest** (Finding #13): Already fixed — `failedDependencies` list in `ViewManifest` (line 15), tracked in `downloadAndLinkDependencies` (line 239). Verified.

All logic/correctness fixes are already in the committed code. **Validation only required** — run tests, verify behavior.

#### 2. Tech Debt Items

- **`caseSensitive` → `isWindows` naming** (Finding #30): Already fixed. Verified.
- **`NoOpNormalizationService` as `object`** (Finding #27): Already fixed. Verified.
- **`SyncMode` in `ViewModels.kt`** (Finding #29): Already in the service file — move it to `ViewModels.kt`.
- **`NormalizationService.normalize()` as suspend** (Finding #32): Already fixed. Verified.
- **Dead comment in ViewCleanupService** (Finding #34): Already fixed. Verified.
- **`readTimestamp()` optimization** (Finding #35): Already fixed — parses only timestamp from JSON. Verified.
- **Duplicate `createNpmProject` helper** (Finding #39): Already fixed — `IntegrationTestHelpers.kt` exists. Verified.
- **Bounded caches** (Finding #30 / Invariant #30): `viewCache` and `syncMutexes` are unbounded. Add bounded-size eviction (e.g., LinkedHashMap with removeEldestEntry or max-size check).
- **Error message sanitization** (Finding #22 / Invariant #24): Some error messages may still contain absolute paths. Audit `SourcesViewService`, `SyncCheckTools`, `DependencySourcesDownloader` exception messages.
- **`createDirectories()` side effects** (Finding #28): `SourcesMcpEnvironment.init` block still creates directories. Either make lazy or document as intentional.

#### 3. Spec Documentation Updates

Update the following openspec specs in `openspec/changes/view-directory-management/`:

 Finding | Doc to Update | Change |
---------|---------------|--------|
 #4 | `specs/view-directory-creation/spec.md` | `casKey` format: `{algorithm}-{hash}` (hyphen, not colon) |
 #40 | `design.md` Decision 2, spec docs | `sync()` signature uses `SyncMode` enum, not `fresh`/`redownload` booleans |
 #41 | `design.md` Decision 9, spec docs | Document scope suffix-matching (`endsWith(":$userScope")`) |
 #42 | `specs/view-directory-creation/spec.md` | `redownload` mode — CAS keys are deterministic, not "new locations" |
 #43 | `specs/view-directory-creation/spec.md` | Add error-handling scenarios |
 #44 | `specs/view-cleanup/spec.md` or code | Either implement env var reading for maxAge/cleanupInterval, or update spec to remove "configurable via env" claim |
 #45 | `design.md` Decision 14 | Remove `ViewServiceConfig` reference or implement it |
 #46 | `specs/view-directory-creation/spec.md` | Document stale cache entry validation (`getValidCachedView`) |
 #47 | `specs/view-directory-creation/spec.md` | Document `check()` under I/O errors / corrupt manifest |
 #48 | `design.md` / `lifecycle-management.md` | Align lifecycle diagrams |

#### 4. Cache Boundedness

Add bounded-size eviction to `SourcesViewService`:

```kotlin
// In SourcesViewService companion object
private const val MAX_CACHE_SIZE = 100

// Replace direct ConcurrentHashMap access with an evicting wrapper
private val viewCache = object : LinkedHashMap<ViewCacheKey, SessionView>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ViewCacheKey, SessionView>?): Boolean {
        return size > MAX_CACHE_SIZE
    }
}.let { Collections.synchronizedMap(it) as ConcurrentHashMap<ViewCacheKey, SessionView> }
```

#### 5. Error Message Sanitization

- In `SourcesViewService.createJunction()`, replace absolute paths in exception messages with session-relative identifiers or `pkg.id.toCoordinates()`.
- In `SyncCheckTools`, the `catch (e: Exception)` blocks already sanitize (use generic "Internal error" messages). Verify.
- In `DependencySourcesDownloader`, verify error messages don't leak absolute `tempDir` or `targetDir` paths to the MCP client.

### Files to Modify

 File | Changes |
------|---------|
 `src/main/kotlin/dev/rnett/sources/mcp/SourcesViewService.kt` | Move `SyncMode` to ViewModels.kt; add cache boundedness; sanitize error messages |
 `src/main/kotlin/dev/rnett/sources/mcp/ViewModels.kt` | Add `SyncMode` enum |
 `src/main/kotlin/dev/rnett/sources/mcp/SourcesMcpEnvironment.kt` | Document `createDirectories()` side effects or make lazy |
 `src/main/kotlin/dev/rnett/sources/mcp/ViewCleanupService.kt` | Read `SOURCES_VIEW_MAX_AGE_HOURS`, `SOURCES_VIEW_CLEANUP_INTERVAL_MINUTES` from env |
 `openspec/changes/view-directory-management/design.md` | Multiple spec updates (see table above) |
 `openspec/changes/view-directory-management/specs/view-directory-creation/spec.md` | Multiple spec updates (see table above) |
 `openspec/changes/view-directory-management/specs/view-cleanup/spec.md` | Update cleanup config spec |
 `openspec/changes/view-directory-management/specs/sync-check-tools/spec.md` | Update tool signature docs |

### Architecture Diagram

```mermaid
graph TD
    subgraph "Phase 0: Remaining Work"
        A[Code Fixes] --> A1[Validate existing fixes]
        A --> A2[Move SyncMode to ViewModels.kt]
        A --> A3[Add cache boundedness]
        A --> A4[Sanitize error messages]
        A --> A5[Env var reading in ViewCleanupService]
        
        B[Spec Updates] --> B1[casKey format #4]
        B --> B2[SyncMode signature #40]
        B --> B3[Scope matching doc #41]
        B --> B4[redownload CAS doc #42]
        B --> B5[Error scenarios #43, #47]
        B --> B6[Cleanup config #44]
        B --> B7[ViewServiceConfig ref #45]
        B --> B8[Cached validation doc #46]
        B --> B9[Lifecycle diagrams #48]
        
        C[Invariants] --> C1[Already in AGENTS.md ✅]
    end
```

### Risks

- **Spec drift**: Some specs may reference concepts not in the code. Each change must be verified against actual implementation.
- **`runBlocking` in `FileLockManager`**: The review recommends removing it, but the call site is in `Dispatchers.IO`. We'll document the rationale rather than change it, to avoid introducing new bugs.

# Testing

### Validation Approach

All changes will be verified through:
1. `./gradlew test` — all unit tests must pass (currently 79/79)
2. `./gradlew compileIntegrationTestKotlin` — integration tests must compile
3. `./gradlew integrationTest` — integration tests must pass

### Key Scenarios

- Verify `SourcesViewServiceTest` tests pass with cache boundedness changes
- Verify `ViewCleanupServiceTest` tests pass with env var configuration
- Verify no test regressions from moving `SyncMode` enum

### Edge Cases

- Cache size exceeding `MAX_CACHE_SIZE` with eviction
- Error messages from `SourcesViewService`, `SyncCheckTools`, `DependencySourcesDownloader` do not contain absolute filesystem paths
- `ViewCleanupService` correctly reads env vars and falls back to defaults

# Delivery Steps

### ✓ Step 1: Audit and validate existing logic/correctness fixes
Confirmed that findings #1, #2, #3, #5, #13, #15 are already properly fixed in the committed code. All 79 tests pass, integration tests compile and pass. No changes needed for these items — only validation.

### ✓ Step 2: Move SyncMode enum and add cache boundedness to SourcesViewService
- Moved `SyncMode` enum from `SourcesViewService.kt` to `ViewModels.kt`
- Added `MAX_CACHE_SIZE = 100` constant and `evictCacheIfNecessary()` bounded eviction to `viewCache`
- `syncMutexes` cleanup already existed in `finally` block; eviction also cleans up paired mutexes
- `./gradlew test` passes (79/79)

### ✓ Step 3: Sanitize error messages and fix remaining code-level issues
- Sanitized `createJunction()` exception messages to use filename-only identifiers instead of absolute paths
- Added env var reading to `ViewCleanupService` (`SOURCES_VIEW_MAX_AGE_HOURS`, `SOURCES_VIEW_CLEANUP_INTERVAL_MINUTES`)
- Documented `createDirectories()` side effect in `SourcesMcpEnvironment` as intentional with KDoc
- `./gradlew test` passes (79/79) and `./gradlew compileIntegrationTestKotlin` compiles successfully

### ✓ Step 4: Update openspec design and spec documents to match implementation
- `design.md`: Updated Decision 2 to use SyncMode enum, Decision 9 to document scope suffix-matching, Decision 14 to remove env var claim
- `specs/view-directory-creation/spec.md`: Verified casKey format (already correct), redownload CAS doc (already accurate), error scenarios verified, stale cache validation documented
- `specs/view-cleanup/spec.md`: Updated to document env var support for maxAge and cleanupInterval
- `specs/sync-check-tools/spec.md`: Aligned tool signatures with actual MCP tool parameters, added fresh/redownload to SyncMode mapping section