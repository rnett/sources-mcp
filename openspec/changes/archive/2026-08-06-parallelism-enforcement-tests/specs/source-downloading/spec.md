## ADDED Requirements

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
