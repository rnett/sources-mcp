## Modified Capabilities
- `cas-garbage-collection`: Adds requirements for safe traversal of child names referenced in manifests during GC reachability analysis.
- `read-sources`: Adds requirements for the safe deserialization of view manifests during directory scanning and cleanup.

## Out of Scope
- Production code is out of scope EXCEPT for bounded fixes at `SourcesViewService.scanViewManifests` and `CasGarbageCollector.referencedChildName` to (a) reject UNC prefixes `\\` and `//`, and (b) validate the raw deserialized string before any `Path.of`, `resolve`, or URL construction. These fixes are tied directly to the identified gap tests. Parser policy (`ignoreUnknownKeys`) is explicitly out of scope.
- Implementation of new capabilities.
- Modification of other existing specs outside the target capabilities.

## Why
Phase 5 item 3 is substantially already implemented — 6 manifest-safety tests in `SourcesViewServiceTest.kt:1029-1187` plus GC safety tests in `CasGarbageCollectorTest.kt:68-108,212-218` — this change formalizes that coverage into the spec, closes only verified remaining gaps, and adds the missing spec requirement (mirroring the `parallelism-enforcement-tests` precedent).

## Impact
Increases the reliability and security of the server by ensuring that malicious on-disk manifests cannot trigger unsafe filesystem operations or server instability.
