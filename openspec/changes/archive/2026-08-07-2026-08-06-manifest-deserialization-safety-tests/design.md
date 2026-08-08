## Design Intent
The goal is to formalize and verify the "defense-in-depth" approach to manifest deserialization. The server must treat `manifest.json` files as untrusted input. Safety checks must occur immediately after parsing and before any `Path` resolution or filesystem access. This change aligns the project with Invariant #17 (manifest safety).

## Capability Delta Target
This change extends two existing capabilities:
1. `cas-garbage-collection`: To ensure GC does not follow malicious child-name references in manifests.
2. `read-sources`: To ensure view discovery and cleanup are not compromised by malformed manifests.

## Design Decisions
- **Option A (Approved)**: Extend existing capabilities. This is preferred over creating a new `manifest-deserialization-safety` capability because the safety logic is tightly coupled with the functional requirements of GC and View registration.
- **Fail-closed GC abort**: The decision to abort the entire GC cycle when a corrupt manifest is encountered is intentional. This ensures that no deletions occur if the reachability set is incomplete or untrustworthy, though it means a single corrupt manifest blocks all GC deletions (availability impact).
- **Inside-CAS `..` normalization**: Normalization that results in a path still inside the CAS root is deliberately accepted to avoid regressions in existing valid (though unusual) manifest structures, matching `CasGarbageCollector.kt:259`.
- **Bounded production fixes**: Production code changes are limited to bounded fixes at `SourcesViewService.scanViewManifests` and `CasGarbageCollector.referencedChildName` to reject UNC prefixes (`\\` and `//`) and validate raw strings before `Path` construction. Rationale: current checks only cover `\\` before `Path.of`, leaving a gap for `//` and raw string validation, which Invariant #17 mandates.

### Validation Coverage Differs Per Parser
The safety contract is that EACH parser validates its own governed fields — NOT an identical rejection set. Only manifest byte-size > 10 MiB is a genuinely shared rejection domain.
- **Scan** validates `projectRoot` + `dependencies.size` + manifest size.
- **GC** validates `dependencies[].casKey` + manifest size.

### JSON Strictness and Unknown-Field Handling
The system exhibits an intentional divergence in JSON parsing strictness between view scanning and garbage collection. 
- `SourcesViewService.scanViewManifests` uses a strict configuration (at `SourcesViewService.kt:59`) and SHALL reject manifests containing unknown fields.
- `CasGarbageCollector` uses a lenient configuration (`ignoreUnknownKeys=true` at `CasGarbageCollector.kt:51`) and SHALL accept/ignore unknown fields.

This documented divergence aligns with Invariant #32, ensuring that behavioral deviations from exact matching are explicit and not treated as specification bugs. Unifying strictness was rejected because:
1. **Availability**: Forcing GC to be strict would cause it to fail-closed and abort the entire cycle upon encountering any unknown field, creating a regression in GC availability.
2. **Safety**: Making the scan lenient would weaken the overall safety posture for new view registration.

## Verification Plan
Verification will be achieved through a phased test suite targeting the following gaps:
- **UNC Paths**: Verify `\\` and `//` are rejected across all OS environments.
- **Traversal**: Verify that `..` segments escaping the CAS root (resolving outside CAS, to an absolute path, or to UNC) are rejected. Normalization that results in a path still inside the CAS root (e.g., `a/../b`) is accepted/protected (non-regression, per `CasGarbageCollector.kt:259` and `CasGarbageCollectorTest.kt:95,99,107`).
- **Boundaries**: Exact boundary tests for manifest size (10 MiB) and dependency count (50,000).
- **Schema**: Rejection of syntactically valid JSON that deviates from the `ViewManifest` schema.
- **Timestamps**: Robustness of `ViewCleanupService` against garbage timestamp strings.

### Boundaries
- Manifest size: 10 MiB (`MAX_MANIFEST_SIZE`)
- Dependency count: 50,000 (`MAX_DEPENDENCIES`)
- projectRoot length: 4096 chars (`MAX_PROJECT_ROOT_LENGTH`)

## Invariants Enforced
- **#17 (Manifest Safety)**: Primary enforcement point for rejected paths and sizes.
- **Existing Baseline Evidence**: Invariants #24 (Error Sanitization) and #25 (Cancellation Propagation) are present as baseline evidence (synced `read-sources/spec.md:77,82`, `ReadSourcesToolsTest.kt:161`) but are not targets of new verification in this change.
- **Rationale for removal**: Invariants #15 and #19 are not exercised by the manifest-deserialization paths and are removed from this change's scope.

## Risks
- **False Positives**: Overly restrictive path validation might reject legitimate non-standard project roots on some environments.
- **Performance**: Adding multiple string checks to every manifest scan is negligible given the small number of manifests per project.
