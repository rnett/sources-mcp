# Dependency Analysis Spec

## Purpose

The purpose of this capability is to provide comprehensive dependency analysis across various ecosystems using the OSS Review Toolkit (ORT).
## Requirements
### Requirement: Analyze Project Root

The system SHALL accept a project root path and perform a dependency analysis using ORT.

#### Scenario: Successful Analysis

- **WHEN** a valid project root (e.g., a directory with a `build.gradle.kts` or `package.json`) is provided
- **THEN** the system SHALL return a path to a generated ORT result file

### Requirement: Support Multiple Ecosystems

The system SHALL support analysis for common package managers, specifically Gradle and NPM.

#### Scenario: Analyze Gradle Project

- **WHEN** a Gradle project root is provided to the analyzer
- **THEN** the analyzer SHALL successfully identify the project's dependencies and include them in the result

#### Scenario: Analyze NPM Project

- **WHEN** an NPM project root is provided to the analyzer
- **THEN** the analyzer SHALL successfully identify the project's dependencies and include them in the result

### Requirement: Handle Analysis Failures

The system SHALL throw an informative exception if the dependency analysis fails to complete.

#### Scenario: Invalid Project Root

- **WHEN** an empty directory or a non-existent path is provided as a project root
- **THEN** the system SHALL throw an exception indicating the failure

### Requirement: Dependency Analysis Execution

The `DependencyAnalyzer` SHALL run the OSS Review Toolkit (ORT) Analyzer against a provided project directory and return an `OrtResult` representing the dependency graph. The analyzer MUST filter out the `Unmanaged` package manager from the
available factories to ensure it only reports on explicitly supported ecosystems and accurately throws errors for empty or unsupported directories.

#### Scenario: Analyze Supported Project

- **WHEN** a valid project directory (e.g., Gradle, NPM) is analyzed
- **THEN** the analyzer returns an `OrtResult` containing the project metadata and dependency graph

#### Scenario: Analyze Unsupported or Empty Directory

- **WHEN** an empty directory or a directory without supported package manager manifests is analyzed
- **THEN** the analyzer throws an `IllegalArgumentException` indicating no supported projects were found

### Requirement: Caching Dependency Results

The `DependencyCacheService` SHALL cache the results of dependency analysis based on a SHA-256 hash of the managed files' contents to speed up subsequent runs on unchanged projects. It MUST only hash actual files, ignoring any directories
that might be erroneously included in the `ManagedFileInfo`.

#### Scenario: Cache Hit

- **WHEN** the same project directory is analyzed multiple times without changes
- **THEN** the analyzer retrieves the `OrtResult` from the cache instead of re-running ORT

#### Scenario: Cache Miss on File Modification

- **WHEN** a managed file (e.g., `pom.xml`) is modified
- **THEN** the analyzer re-runs ORT and updates the cache with the new result

### Requirement: Scope-Aware Staleness Check via check_dependencies

The system SHALL provide an MCP tool `check_dependencies` that performs a lightweight, scope-aware staleness check for a project's synced dependency source view without downloads or analysis. The tool SHALL expose a required nonblank `projectRoot` and an optional `scopes` array selecting which synced view is checked.

**Tool Signature:**

```
check_dependencies(
  projectRoot: String,        # Required. Absolute path to the project root directory.
  scopes?: String[]           # Optional scope set. Omitted/empty = newest view regardless of scope variant.
) → {
  viewExists: Boolean,       # Whether a matching view exists
  fresh: Boolean,            # stored depHash == currentDepHash
  age: String?,              # ISO-8601 duration since view creation (null if no view)
  depHash: String?,          # Stored hash from manifest (null if no view/manifest)
  currentDepHash: String,    # Freshly computed hash of declaration files
  dependencyCount: Int?,     # Dependencies in the stored manifest
  scopes: String             # Matched view's scopes, sorted & comma-joined; (all) or N/A
}
```

**Annotations:** `readOnlyHint=true`, `destructiveHint=false`, `idempotentHint=true`.

The tool SHALL remain lightweight: it MUST NOT run ORT analysis or download sources. It only hashes declaration files and reads manifests.

`projectRoot` SHALL be validated with the exact ordered contract of `read_dependency_sources`:
1. `projectRoot exceeds 4096 characters` → error
2. `projectRoot must be an absolute path` → error
3. `projectRoot must be a local path (UNC paths are not supported)` → error

Validation is path-free (no filesystem access before validation); the ordered messages are exact and surfaced with `isError=true`.

Scope entries SHALL be opaque case-sensitive strings: no blank rejection, no validation against the project's scope universe. Duplicates SHALL be deduped (set semantics), order-insensitive, case-sensitive. There is no wildcard value.

#### Scenario: Check is cheap

- **WHEN** `check_dependencies` is called
- **THEN** no downloads are initiated and no ORT analysis is performed (only manifest reading and dep-file hashing)

#### Scenario: Ordered root validation

- **WHEN** `check_dependencies` is called with a 4097-character root, a relative root, or a UNC root
- **THEN** the server returns the corresponding exact message (`projectRoot exceeds 4096 characters` / `projectRoot must be an absolute path` / `projectRoot must be a local path (UNC paths are not supported)`) with `isError=true`

#### Scenario: Unknown scope is not an error

- **WHEN** `check_dependencies` is called with a scope name that was never synced
- **THEN** the server returns `viewExists: false`; if a view was synced under that name it returns that view (possibly zero-dependency)

### Requirement: View Selection Uses Exact Scope-Set Identity

When `scopes` is non-empty, the system SHALL select only a view whose stored manifest scope set EQUALS the requested set exactly (case-sensitive, order-independent set equality). Views synced for the same project with any other scope selection — including the all-scopes view — MUST NOT be considered. When `scopes` is omitted/empty, every scope variant for the project SHALL be eligible.

Eligible candidates SHALL be gathered from BOTH view layers before a winner is selected:
1. In-memory cache: entries whose normalized project root matches the request and whose view directory still exists (entries whose directory is missing are evicted, as in `getValidCachedView`; a check SHALL NOT add entries). When `scopes` is non-empty, only entries whose manifest scope set equals the requested set are eligible.
2. On-disk scan: view directories under the views root whose manifest passes the existing safety validation, whose resolved project root matches, and — when `scopes` is non-empty — whose manifest scope set equals the requested set.

Candidates from both layers that share a `sessionId` denote the same view and SHALL be collapsed to a single candidate; if a cached manifest and the on-disk manifest ever disagree, the on-disk manifest is authoritative.

A single deterministic winner SHALL be selected from all eligible candidates — never by layer priority. The winner is the candidate with the greatest `(timestamp, sessionId)` comparison key, where:
- timestamps are parsed to `java.time.Instant` and compared chronologically; raw ISO-8601 strings MUST NOT be compared lexicographically (mixed-precision instant strings such as `T00:00:00Z` vs `T00:00:00.500Z` do not sort chronologically as strings);
- a manifest whose timestamp cannot be parsed ranks as `Instant.EPOCH` (oldest), so it is selected only when no better candidate exists;
- equal timestamps are broken by lexicographically greater `sessionId`; sessionIds are unique per view, so the order is total and exactly one winner exists.

When no candidate is eligible, the result SHALL be `viewExists: false`. A check call SHALL NOT populate the in-memory cache.

**Transparency note:** the stored scopes are the filters requested at sync time. Dependency-level inclusion during that sync is `depScope == userScope || depScope.endsWith(":$userScope")`, OR-combined across requested scopes — the same predicate as `read_dependency_sources`. View selection does NOT use that predicate; it keys on exact scope-set identity (`ViewCacheKey`/`ViewManifest.scopes`).

#### Scenario: Scoped check selects identically-scoped view

- **WHEN** `check_dependencies` is called with `scopes = ["devDependencies"]` and both an all-scopes view and a `devDependencies`-scoped view exist
- **THEN** the server returns the identically-scoped view's `dependencyCount`/`scopes`, not the all-scopes view

#### Scenario: Only all-scopes view exists

- **WHEN** `check_dependencies` is called with `scopes = ["devDependencies"]` but only an all-scopes view exists for the project
- **THEN** the server returns `viewExists: false`

#### Scenario: Scope-set identity is order- and case-sensitive

- **WHEN** `check_dependencies` is called with `scopes = ["b", "a"]` for a project synced with `["a", "b"]`
- **THEN** the server matches the view; calling with `scopes = ["A", "b"]` does NOT match a view synced `["a", "b"]`

#### Scenario: Deleted view directory with live cache entry

- **WHEN** `check_dependencies` is called and an in-memory cache entry exists for the exact scope-set but the view directory has been deleted
- **THEN** the server returns `viewExists: false`

#### Scenario: Check does not populate the cache

- **WHEN** `check_dependencies` is called
- **THEN** the in-memory cache is left unpopulated (check has no side effect of caching)

#### Scenario: Newest view wins across cache and disk
- **WHEN** `check_dependencies` is called and an older view for the matching scope selection is held in the in-memory cache while a newer view with the same scope selection exists on disk (e.g., synced by another process, or its cache entry was evicted)
- **THEN** the server selects the newer on-disk view; the cache MUST NOT shadow a newer on-disk generation (same rule for scoped and empty-scope lookups)

#### Scenario: Multiple on-disk generations with the same scope set
- **WHEN** several on-disk views share the exact requested scope set
- **THEN** the server selects the one with the greatest parsed manifest timestamp

#### Scenario: Timestamp tie is broken deterministically
- **WHEN** two eligible candidates carry identical parsed timestamps
- **THEN** the candidate with the lexicographically greater `sessionId` wins, and repeated checks return the same winner

#### Scenario: Timestamps compare chronologically, not as strings
- **WHEN** one eligible manifest timestamp is `…T00:00:00Z` and another is `…T00:00:00.500Z`
- **THEN** the `…T00:00:00.500Z` view wins (chronological instant comparison)

### Requirement: Scope-Aware Check Result Rendering

The system SHALL render the check result with `viewExists`, `fresh`, `age`, `depHash`, `currentDepHash`, `dependencyCount`, a `scopes` field, plus `failedDependencies:`/`error:` blocks when present. The `scopes` field SHALL render the matched view's stored scopes sorted and comma-joined, `(all)` for an unscoped view, and `N/A` when no view matched. The result SHALL be `fresh` iff stored `depHash == currentDepHash`; if the hash cannot be computed, `currentDepHash` SHALL render empty and the view fields SHALL render `N/A`/false (not an error).

Execution failures SHALL return `isError=true` with path-free messages. `CancellationException` SHALL propagate unchanged through the entire check path (invariant #25): the service SHALL rethrow a `CancellationException` raised during declaration-file hash computation before mapping failures — it MUST NOT be converted into the empty-hash non-error result — and the tool SHALL rethrow `CancellationException` before its generic catch. Ordinary hash-computation failures remain the specified non-error empty-hash result. Multiple scopes combine as a union/set identity for view selection; OR applies to dependency inclusion at sync time — both documented.

**Service signature:** `suspend fun check(projectRoot: Path, scopes: Set<String> = emptySet()): StalenessCheck`. `StalenessCheck` SHALL gain `scopes: Set<String> = emptySet()` (default keeps existing call sites compiling).

#### Scenario: Fresh scoped view

- **WHEN** `check_dependencies` is called and a matching view exists with stored `depHash == currentDepHash`
- **THEN** the response renders `viewExists: true`, `fresh: true`, `age: <duration>`, `depHash: <hash>`, `currentDepHash: <same>`, `dependencyCount: <n>`, and `scopes: <sorted, comma-joined>`

#### Scenario: Stale scoped view

- **WHEN** `check_dependencies` is called and a matching view exists but stored `depHash` differs from `currentDepHash`
- **THEN** the response renders `viewExists: true`, `fresh: false`, and differing `depHash`/`currentDepHash` values

#### Scenario: Hash computation failure

- **WHEN** `check_dependencies` is called and `currentDepHash` cannot be computed due to an I/O error
- **THEN** `currentDepHash` renders empty and the view fields render `N/A`/false (not an error)

#### Scenario: Cancellation during hash computation propagates
- **WHEN** `check_dependencies` is invoked and the coroutine is cancelled while the service computes the declaration-file hash
- **THEN** the `CancellationException` reaches the caller unchanged — the server MUST NOT return the empty-hash non-error result and MUST NOT render an `error:`/`isError` response

#### Scenario: No view matched

- **WHEN** `check_dependencies` is called and no view exists for the requested scope selection
- **THEN** the response renders `viewExists: false`, `fresh: false`, `age: N/A`, `depHash: N/A`, `dependencyCount: N/A`, and `scopes: N/A`

