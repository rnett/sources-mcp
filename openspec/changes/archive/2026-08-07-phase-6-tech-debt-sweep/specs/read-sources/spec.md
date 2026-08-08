## MODIFIED Requirements

### Requirement: View Manifest Deserialization Safety

The system SHALL ensure that view manifests are validated for structural integrity, size, and path safety before any filesystem resolution occurs.

#### Scenario: projectRoot UNC rejection
- **WHEN** `ViewStalenessChecker.scanViewManifests` deserializes `manifest.json` with `projectRoot` starting with `\\` or `//`
- **THEN** the view is marked invalid/corrupt and excluded; no `Path.of` is called on the raw string before the check; SHALL validate raw `projectRoot` before `Path.of` or `resolve`.

#### Scenario: projectRoot absolute local path requirement
- **WHEN** `projectRoot` is not a well-formed absolute local path
- **THEN** the view is marked invalid/corrupt and excluded.

#### Scenario: Dependency-count boundary
- **WHEN** the manifest dependency count equals 50,000 (`MAX_DEPENDENCIES`)
- **THEN** it is accepted; WHEN 50,001 THEN it is rejected. (Documented as scan-only requirement).

#### Scenario: projectRoot string length boundary
- **WHEN** `projectRoot` string length is ≤ 4096 characters (`MAX_PROJECT_ROOT_LENGTH`)
- **THEN** it is accepted; WHEN 4097 characters THEN it is rejected.

#### Scenario: Manifest byte-size boundary
- **WHEN** serialized manifest size is ≤ 10 MiB (`MAX_MANIFEST_SIZE = 10L * 1024 * 1024`)
- **THEN** it is accepted; WHEN it exceeds the limit THEN it is rejected/invalid. (Shared rejection domain with GC).

#### Scenario: Schema-invalid JSON rejected
- **WHEN** manifest JSON is syntactically valid but missing required fields, empty, or wrong types
- **THEN** the manifest is invalid and the view excluded.

#### Scenario: Unknown-field extension — intentional divergence
- **WHEN** a manifest is syntactically valid with all safety-governed fields well-formed but contains extra unknown fields
- **THEN** `ViewStalenessChecker.scanViewManifests` SHALL reject it (strict — strict `Json` configuration in `ViewStalenessChecker.kt`, re-verify `file:line` against HEAD at materialization) while `CasGarbageCollector.collectUnderBarrier` SHALL accept/ignore it (lenient, `ignoreUnknownKeys=true`, `CasGarbageCollector.kt:51`, collection at `CasGarbageCollector.kt:84`). This divergence is intentional and documented; it is NOT part of the parity contract. `CasGarbageCollector` and its lenient decoding are unchanged and out of scope for this change (see design.md:18).

#### Scenario: Nonexistent-but-format-valid roots do not grant validity
- **WHEN** `projectRoot` is a well-formed absolute local path that does not exist
- **THEN** the view is treated as orphan/invalid without throwing.
