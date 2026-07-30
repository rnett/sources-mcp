# KMP Cross-Artifact Deduplication

## Purpose

The system SHALL prevent duplicate source files from KMP common and platform artifacts from appearing twice in a session view or search results. It SHALL compare already-normalized CAS entries during view assembly, preserve immutable CAS data, retain platform-specific files that differ from common files, and keep sources available when deduplication cannot be completed.

## ADDED Requirements

### Requirement: KMP Pair Identification by Suffix Convention

The system SHALL identify candidate KMP pairs from the resolved package list using group, base name, and the known platform suffix set. A platform package name SHALL be matched only when it ends with a known suffix. The resolver SHALL remove the trailing suffix, derive the platform label without the leading hyphen, and look up the common package using the same group and the resulting base name. Naming SHALL only enable comparison; content equality SHALL determine whether any file is excluded.

#### Scenario: JVM platform package pairs with a common package

- **WHEN** the resolved package list contains `org.example:library` and `org.example:library-jvm` with normalized CAS entries
- **THEN** the resolver emits one pair containing the common package, the JVM platform package, and the platform label `jvm`

#### Scenario: All known platform suffixes are recognized

- **WHEN** a package name ends with any suffix in the configured KMP trigger set, including `-jvm`, `-js`, `-wasm-js`, `-ios-arm64`, `-linux-x64`, or `-mingw-x86`
- **THEN** the resolver treats the package as a platform candidate and derives the corresponding suffix label without its leading hyphen

#### Scenario: Missing common package leaves platform standalone

- **WHEN** the resolved package list contains `org.example:library-jvm` but does not contain `org.example:library`
- **THEN** the resolver emits no pair and the platform artifact remains eligible for normal unmodified linking

#### Scenario: Common package without a platform package remains unchanged

- **WHEN** the resolved package list contains `org.example:library` but contains no package whose group and base name pair with a known platform suffix
- **THEN** the resolver emits no pair and the common artifact remains eligible for normal unmodified linking

#### Scenario: One common package pairs with multiple platforms

- **WHEN** the resolved package list contains `library`, `library-jvm`, and `library-js` in the same group
- **THEN** the resolver emits independent common/JVM and common/JS pairs, and processing either pair does not remove or alter the other platform artifact
#### Scenario: Longest suffix match takes precedence
- **WHEN** a package is named `library-wasm-js` and both `-js` and `-wasm-js` are in the suffix registry
- **THEN** the resolver selects the longest suffix `-wasm-js`, deriving base `library` with label `wasm-js` (not base `library-wasm` with label `js`)

### Requirement: Content-Based Cross-Artifact Deduplication

For each resolved common/platform pair, the system SHALL compare the common artifact's normalized CAS tree against the platform artifact's tree by byte-for-byte content hash. A platform file SHALL be excluded when its content hash matches any file in the common artifact, irrespective of relative path. Platform files at a path also present in the common artifact but with different content SHALL be retained under a platform-suffixed name. Platform files unique in both content and path SHALL be retained at their original relative path.

#### Scenario: Identical content at different paths is excluded

- **WHEN** a platform file at `src/jvmMain/Foo.kt` has the same content hash as a common file at `src/commonMain/internal/Foo.kt`
- **THEN** the platform file is excluded from the link plan, and the file appears only once in the session view and search index

#### Scenario: Different content at same path is retained with suffix

- **WHEN** both trees contain `src/Actuals.kt` but their byte content differs
- **THEN** the platform file is retained under a platform-suffixed name and the common file remains at its original name

#### Scenario: Platform-only file is untouched

- **WHEN** a file exists only in the platform normalized CAS tree
- **THEN** the file is retained under its original relative path

#### Scenario: Pair comparison uses normalized CAS entries

- **WHEN** a pair has normalized CAS keys produced by the Phase 2a pipeline
- **THEN** the calculator reads those normalized trees without changing either CAS entry and does not invoke ORT source discovery

### Requirement: Platform Suffixing of Colliding Files

When a platform file collides with a common file by relative path but differs in content, the system SHALL insert the platform label before the final extension. A file without an extension SHALL receive the label as a new suffix. The link SHALL target the original immutable CAS file while exposing the suffixed name in the session view.

#### Scenario: Kotlin file receives JVM suffix

- **WHEN** `Actuals.kt` differs between a common artifact and a `jvm` platform artifact
- **THEN** the platform view exposes the platform file as `Actuals.jvm.kt` and the common view retains `Actuals.kt`

#### Scenario: Multi-dot file preserves the final extension

- **WHEN** `Actuals.test.kt` differs between a common artifact and a `js` platform artifact
- **THEN** the platform view exposes the file as `Actuals.test.js.kt`

#### Scenario: File without extension receives an appended label

- **WHEN** `README` differs between a common artifact and an `ios-arm64` platform artifact
- **THEN** the platform view exposes the file as `README.ios-arm64`

#### Scenario: Hyphenated platform label is preserved

- **WHEN** a collision is processed for the `wasm-js` platform
- **THEN** the generated name contains `.wasm-js` immediately before the final extension

#### Scenario: Suffix renaming does not mutate CAS

- **WHEN** the platform link plan contains a suffix rename
- **THEN** the system creates a per-file link or supported fallback copy in the view and leaves the normalized CAS file at its original relative path and content

### Requirement: In-Memory Dedup Cache with Bounded Size

The system SHALL cache `DedupResult` values in a process-local, bounded, access-ordered cache keyed by the triple `(commonNormalizedCasKey, platformNormalizedCasKey, platformLabel)`. A cache hit SHALL avoid the pair tree walk. The cache SHALL use `computeIfAbsent` or equivalent atomic coordination so concurrent requests for one pair compute its result once. A changed CAS key SHALL naturally miss the old entry. The default maximum size SHALL be 100 entries, with LRU (access-ordered) eviction. If a configured value exceeds 100, the system SHALL silently clamp it to 100; no error SHALL be raised.

#### Scenario: Cache hit reuses a result

- **WHEN** the same common normalized CAS key, platform normalized CAS key, and platform label are requested after a result has been calculated
- **THEN** the cache returns the existing `DedupResult` without walking either CAS tree again

#### Scenario: CAS-key change invalidates naturally

- **WHEN** either artifact changes and receives a new normalized CAS key, or a different platform label is used
- **THEN** the new pair key misses the prior cache entry and the calculator computes a result for the new content

#### Scenario: Cache stays within its configured cap

- **WHEN** pair results are inserted beyond the configured maximum entry count
- **THEN** the cache evicts least-recently-used entries so its size does not exceed the configured cap

#### Scenario: Recent access protects an entry from eviction

- **WHEN** two entries are present, one is accessed, and a new result must be inserted at the cap
- **THEN** the least recently accessed entry is evicted and the accessed entry remains available

#### Scenario: Concurrent requests share one computation

- **WHEN** multiple concurrent view assemblies request the same uncached pair
- **THEN** exactly one computation populates the result and all callers receive the same logically computed result

### Requirement: Non-KMP Zero-Overhead Gate

Before any deduplication filesystem operation, the system SHALL scan the in-memory package names for a known platform suffix. If no name matches, it SHALL skip pair resolution, CAS tree walking, and dedup cache work, and SHALL use the existing directory-junction linking behavior.

#### Scenario: Non-KMP project skips deduplication

- **WHEN** every resolved package name lacks every known platform suffix
- **THEN** the system performs no deduplication filesystem I/O and links every artifact with the existing directory-junction path

#### Scenario: Gate scans package metadata only

- **WHEN** the suffix gate evaluates a resolved package list
- **THEN** it uses only in-memory names and suffix strings before deciding whether to touch normalized CAS directories

#### Scenario: One matching suffix enters the dedup path

- **WHEN** at least one resolved package name ends with a known platform suffix
- **THEN** the system proceeds to pair resolution and may perform content comparison only for candidate pairs

#### Scenario: Matching suffix with no common remains fail-open

- **WHEN** a package name matches a known suffix but its common package is absent
- **THEN** the system completes pairing without a CAS comparison for that package and links it normally

### Requirement: Fail-Open Error Handling

The system SHALL isolate deduplication failures to the affected common/platform pair. It SHALL rethrow `CancellationException` before handling other exceptions in coroutine code. For other pair-specific failures, it SHALL log a server-side warning containing dependency coordinates and no absolute filesystem paths, then link both artifacts exactly as pre-dedup behavior. A pair failure SHALL not make `sync()` fail or remove source availability.

#### Scenario: Content walk failure preserves both artifacts

- **WHEN** content comparison fails for one common/platform pair because a normalized tree cannot be read
- **THEN** the system logs a sanitized coordinate-based warning, creates normal links for both artifacts, and continues assembling the view

#### Scenario: One failed pair does not affect another

- **WHEN** one common/platform pair fails while another pair in the same view can be compared successfully
- **THEN** the failed pair is linked as-is and the successful pair still receives its exclusions or suffix renames

#### Scenario: Warning excludes absolute paths

- **WHEN** a pair-specific dedup exception is reported
- **THEN** the warning identifies the dependency using coordinates such as `pkg.id.toCoordinates()` and does not include an absolute CAS or project path

#### Scenario: Cancellation propagates

- **WHEN** a coroutine performing deduplication receives a `CancellationException`
- **THEN** the exception is rethrown and the operation does not convert cancellation into a normal fail-open warning

#### Scenario: Missing common download remains available

- **WHEN** a platform artifact is downloaded but its expected common artifact is unavailable
- **THEN** no pair comparison is attempted and the platform artifact remains linked with its complete original source tree

### Requirement: View Assembly Integration (Pre-Symlink Planning)

The system SHALL integrate deduplication after all resolved artifacts have been downloaded and normalized and before any session-view junctions or per-file links are created. The planner SHALL produce an artifact-level link plan. Artifacts with no exclusions or suffix renames SHALL use the existing directory junction fast path; affected platform artifacts SHALL use a constructed directory populated with per-file links or, on Windows without link privileges, file copies for every retained file. The manifest SHALL be written after link materialization.

#### Scenario: Planning precedes linking

- **WHEN** `sync()` has collected the resolved `ViewDependency` list with normalized CAS keys
- **THEN** the system computes the suffix gate, pairs, cache-backed results, and artifact link plans before creating any artifact links

#### Scenario: Unaffected artifact keeps junction fast path

- **WHEN** an artifact has no dedup exclusions or suffix renames
- **THEN** the system creates one directory junction to its normalized CAS entry rather than materializing every file individually

#### Scenario: Affected platform artifact is materialized selectively

- **WHEN** a platform artifact has at least one exclusion or suffix rename
- **THEN** the system creates a real artifact directory, omits excluded files, exposes renamed collisions under their suffixed names, and preserves original paths for all other files

#### Scenario: Windows link fallback preserves availability

- **WHEN** per-file symlinks cannot be created because the Windows environment lacks the required privileges or developer setting
- **THEN** the system copies every retained file for affected constructed-directory artifacts and keeps all required source files available in the view

#### Scenario: Manifest is written after materialization

- **WHEN** all artifact link plans have been applied
- **THEN** the system writes `manifest.json` for the completed session view and does not expose a partially planned artifact layout as complete

#### Scenario: ORT scan count remains unchanged

- **WHEN** a view contains KMP common and platform artifacts
- **THEN** cross-artifact deduplication reads normalized CAS entries only and does not add any invocation of ORT `findManagedFiles()` to the `sync()` flow

### Requirement: Known KMP Target Coverage and Resolution Isolation

The system SHALL maintain the full configured trigger list for JVM, JS, WebAssembly, Android, Android Native, Apple, Linux, MinGW, and related published KMP targets. Gradle configurations ending in `DependenciesMetadata` SHALL not be used as primary source resolution inputs.

#### Scenario: Dependencies metadata configuration is ignored for primary resolution

- **WHEN** ORT exposes a Gradle configuration whose name ends in `DependenciesMetadata`
- **THEN** the system does not use that configuration to select the primary source artifact set for view assembly

#### Scenario: Platform suffix registry covers published target families

- **WHEN** the package list contains a supported target artifact from the configured JVM, JS, Wasm, Android, Apple, Linux, or MinGW families
- **THEN** the suffix gate can recognize the artifact and pair it by the published base-name convention when the common artifact is present
