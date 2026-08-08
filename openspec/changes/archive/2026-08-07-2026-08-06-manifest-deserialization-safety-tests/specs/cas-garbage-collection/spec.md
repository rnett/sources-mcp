## ADDED Requirements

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
