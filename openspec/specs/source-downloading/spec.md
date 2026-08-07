# Capability: Source Downloading

## Purpose

[TBD] This capability handles the downloading and extraction of dependency source code using the OSS Review Toolkit (ORT) and manages its storage in the Content-Addressable Storage (CAS).

## Requirements

### Requirement: Download dependency sources using ORT

The system MUST download the source code for a given dependency using the OSS Review Toolkit (ORT) if it is not already available in the CAS.

#### Scenario: Source not in CAS

- **WHEN** a download is requested for a dependency not present in the CAS
- **THEN** the system uses ORT to fetch the sources and stores them in the CAS

#### Scenario: Source already in CAS

- **WHEN** a download is requested for a dependency already present in the CAS
- **THEN** the system returns the path to the existing CAS entry without re-downloading

### Requirement: Atomic extraction to CAS

The system MUST extract downloaded sources to a temporary directory and atomically move them to the final CAS destination to prevent readers from observing partial states.

#### Scenario: Successful extraction

- **WHEN** sources are successfully downloaded and extracted to a temporary directory
- **THEN** the temporary directory is atomically moved to the final CAS path

#### Scenario: Atomic move fails

- **WHEN** the atomic move to the CAS directory fails
- **THEN** the system MUST retry the move operation or fail gracefully, ensuring no corrupted state is left in the CAS

### Requirement: Advisory locking for concurrent downloads

The system MUST use an advisory file lock specific to the dependency hash to ensure that concurrent requests for the same dependency do not result in redundant downloads or extraction conflicts.

#### Scenario: Worker acquires lock

- **WHEN** a worker successfully acquires the advisory lock for a dependency hash
- **THEN** it proceeds with downloading and extracting the sources

#### Scenario: Worker is denied lock

- **WHEN** a worker fails to acquire the advisory lock because another worker holds it
- **THEN** it MUST suspend execution and poll until the final CAS directory is created by the lock holder

### Requirement: Force redownload of dependency sources

The system SHALL support a `forceRedownload` parameter that, when true, deletes an existing CAS entry for the dependency hash before re-downloading and re-extracting the sources. When false (default), existing CAS entries are returned without re-downloading.

#### Scenario: forceRedownload replaces existing CAS entry

- **WHEN** a dependency is already in the CAS and `forceRedownload = true` is passed
- **THEN** the existing CAS entry is deleted and the source is re-downloaded and re-extracted

#### Scenario: forceRedownload does not affect normal downloads

- **WHEN** a dependency is already in the CAS and `forceRedownload = false` (default) is passed
- **THEN** the existing CAS entry is returned without re-downloading

### Requirement: Bounded Download Concurrency

The system SHALL enforce the configured parallelism limit for dependency source downloading such that no more than N download operations execute concurrently. Compliant enforcement mechanisms are a `Semaphore`, `flatMapMerge(concurrency = N)`, or `chunked(N)` with per-chunk `awaitAll()` where the maximum concurrency is behaviorally asserted (Invariant #14).

#### Scenario: Limit honored under burst
- **WHEN** 10 packages are downloaded with configured parallelism 2
- **THEN** peak concurrent downloads SHALL be <= 2

### Requirement: Bounded Materialize Concurrency

The system SHALL enforce the same parallelism limit for the junction-materialize phase independently of the download phase.

#### Scenario: Materialize phase isolated
- **WHEN** 10 packages are materialized with parallelism 2
- **THEN** peak concurrent materializations SHALL be <= 2, measured separately from downloads

### Requirement: Parallelism Configuration Wiring

The system SHALL resolve effective parallelism as: if `SOURCES_VIEW_PARALLELISM` is set and parsable as an integer THEN that integer value coerced to at least 1, otherwise `Runtime.getRuntime().availableProcessors()` coerced to at least 1.

#### Scenario: Env var overrides default
- **WHEN** `SOURCES_VIEW_PARALLELISM=3`
- **THEN** effective parallelism SHALL be 3

#### Scenario: Zero or negative coerced to one
- **WHEN** `SOURCES_VIEW_PARALLELISM` is `0` or `-5`
- **THEN** effective parallelism SHALL be 1

#### Scenario: Invalid or missing env var falls back
- **WHEN** the variable is missing or set to a non-integer value
- **THEN** effective parallelism SHALL be `availableProcessors()` coerced to at least 1

### Requirement: Bounded Dedup Hashing Concurrency

`ContentDedupCalculator` SHALL bound concurrent SHA-256 file hashing to `DEFAULT_PARALLELISM` (8) via chunked per-chunk join.

#### Scenario: Dedup hashing limit
- **WHEN** hashing more than 8 platform files
- **THEN** peak concurrent hashes SHALL be <= 8

