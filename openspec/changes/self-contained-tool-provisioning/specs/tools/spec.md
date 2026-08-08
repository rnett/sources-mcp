## Purpose

Self-contained provisioning of the five small ORT helper binaries (python-inspector, nuget-inspector, mix_sbom, bombom, buildozer) into the CAS tools tree on first use, keeping the shipped artifact vendor-free while making helper-backed package managers reliable.

## ADDED Requirements

### Requirement: Lazy Tool Provisioning (New)

The system SHALL provide a `ToolProvisioner` that makes a helper binary available before ORT analysis invokes it, resolving in priority order: (1) an existing verified entry under `cas/tools/<tool>/<version>/<os-arch>`, (2) the system `PATH`, (3) an on-demand download from an allowlisted host, verified by SHA256 and published atomically. The catalog SHALL contain entries for all five helpers: `python-inspector` (0.15.2, satisfies ORT's `[0.9.2,)` requirement), `nuget-inspector` (v0.10.0), `mix_sbom` (v0.10.0), `bombom` (v1.1.1), and `buildozer` (buildtools v8.x). Provisioning SHALL NOT bundle any native binary into the server artifact (Invariant #31).

#### Scenario: Cached tool hit
- **WHEN** a helper binary already exists at `cas/tools/<tool>/<version>/<os-arch>` and matches the catalog SHA256
- **THEN** `ensure()` SHALL return its path without downloading.

#### Scenario: PATH fallback
- **WHEN** the CAS tools entry is absent but the helper is found on `PATH`
- **THEN** `ensure()` SHALL return the PATH binary after a timed availability probe.

#### Scenario: First-use download
- **WHEN** neither the CAS tools entry nor the PATH binary exists
- **THEN** `ensure()` SHALL acquire a per-tool lock, download from an allowlisted host, verify the SHA256, and atomically publish the binary to `cas/tools/<tool>/<version>/<os-arch>`; a checksum mismatch SHALL delete the temporary artifact and fail with a path-free error.

#### Scenario: Unsupported platform
- **WHEN** a tool has no asset for the current os-arch (e.g., bombom on macOS/Windows)
- **THEN** `ensure()` SHALL fail with a path-free unsupported-platform error and SHALL NOT download.

#### Scenario: Offline provisioning failure
- **WHEN** the download fails (network unavailable or host not allowlisted)
- **THEN** `ensure()` SHALL fail with a path-free error including a hint to pre-place the binary at the expected `cas/tools` path or on `PATH`.

### Requirement: ORT PATH Augmentation (New)

Before ORT analysis runs, the `DependencyAnalyzer` SHALL prepend the provisioned `cas/tools/<tool>/<version>/<os-arch>` directories to the `PATH` entry of the environment map seen by ORT's `ProcessCapture` (the map passed to the `PackageManager`), never mutating the global `PATH`. ORT SHALL remain responsible for version checking (`getVersionRequirement`), `PATH` lookup, the `python-inspector` double-run, and `requireSuccess`.

#### Scenario: Provisioned tool is visible to ORT
- **WHEN** `ToolProvisioner.ensure()` returns the provisioned directory for a helper
- **THEN** the per-analysis-call environment map passed to ORT SHALL have that directory prepended to `PATH`, so ORT finds and version-checks the binary without any custom invocation logic.

#### Scenario: Global PATH is not mutated
- **WHEN** the analyzer runs with provisioning enabled
- **THEN** the host process's global `PATH` environment variable SHALL remain unchanged.

### Requirement: Bounded Provisioning Resources (New)

The system SHALL bound all provisioning resources: concurrent downloads bounded by a Semaphore/`flatMapMerge` limit verified by test (#14/#20), subprocess/download calls wrapped in `withContext(Dispatchers.IO)` with timed `waitFor` + `destroyForcibly` (#18/#21), all `catch(Exception)` blocks re-throwing `CancellationException` (#25), the in-memory resolved-path cache bounded (maxSize 16, TTL 24h, #30), and any on-disk catalog data validated before filesystem use (#17).

#### Scenario: Concurrency limit honored
- **WHEN** multiple tools are provisioned concurrently
- **THEN** the number of simultaneous downloads SHALL NOT exceed the configured parallelism.

#### Scenario: Cancellation propagates
- **WHEN** a provisioning coroutine is cancelled mid-download
- **THEN** the cancellation SHALL propagate and the partial temp artifact SHALL be cleaned up.

### Requirement: Garbage-Collection Roots for Tools (New)

The `CasGarbageCollector` SHALL treat the `cas/tools` subtree as GC roots and SHALL retain up to N versions per tool, never deleting the tools tree wholesale.

#### Scenario: Tool versions retained
- **WHEN** garbage collection runs
- **THEN** entries under `cas/tools` SHALL NOT be treated as unreferenced candidates, and at most N versions per tool SHALL be pruned.
