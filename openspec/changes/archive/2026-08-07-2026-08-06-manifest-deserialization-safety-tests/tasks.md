## Tasks

### Phase 0 — Baseline & spec alignment
- [x] Enumerate existing baseline coverage (6 manifest-safety tests in `SourcesViewServiceTest.kt:1029-1187`; GC safety tests in `CasGarbageCollectorTest.kt:68-108,212-218`; #24/#25 baseline at `ReadSourcesToolsTest.kt:161`) and map to requirements.
- [x] Verify constants (`MAX_MANIFEST_SIZE` 10 MiB, `MAX_DEPENDENCIES` 50,000, GC 10 MiB cap) and lock requirement names.
  **Maps to:** design.md Verification Plan
  **Acceptance:** Verified refs; delta wording matches actual code.

### Phase 1 — View manifest validation gaps (SourcesViewServiceTest)
- [x] 1a-fix: Update `SourcesViewService.scanViewManifests` to reject `//` UNC prefixes and validate raw strings before `Path.of`.
  **Maps to:** read-sources spec (UNC rejection)
  **Acceptance:** `//server/share`-style fixture rejected without constructing a Path from the raw string; existing `\\` test still passes; passes on Linux CI.
- [x] Implement `//` UNC rejection test (non-Windows).
  **Maps to:** design.md Verification Plan (UNC Paths)
  **Acceptance:** Power Assert; existing `\\` test still passes.
- [x] Implement schema-invalid-but-parseable JSON tests (empty/missing fields).
  **Maps to:** design.md Verification Plan (Schema)
  **Acceptance:** Manifest is marked invalid and view is excluded.
- [x] Implement 10 MiB manifest size boundary tests (ByteArray-based).
  **Maps to:** design.md Verification Plan (Boundaries)
  **Acceptance:** Value at 10 MiB accepted; above rejected.
- [x] Implement 50,000 dependency count boundary tests (list-size based).
  **Maps to:** design.md Verification Plan (Boundaries)
  **Acceptance:** Value at 50,000 accepted; above rejected.
- [x] Implement nonexistent-but-format-valid root test.
  **Maps to:** read-sources spec (Nonexistent-but-format-valid roots do not grant validity)
  **Acceptance:** View is treated as orphan/invalid without throwing.

### Phase 2 — GC/child-name gaps (CasGarbageCollectorTest)
- [x] 2a-fix: Update `CasGarbageCollector.referencedChildName` to reject `//` UNC prefixes and validate raw strings before `Path.of`.
  **Maps to:** cas-garbage-collection spec (UNC-prefixed child names)
  **Acceptance:** `//server/share`-style fixture rejected without constructing a Path from the raw string; existing `\\` test still passes; passes on Linux CI.
- [x] Verify intermediate `..` variants (reject only escaping-CAS variants; ensure inside-CAS `a/../b` is accepted as non-regression).
  **Maps to:** design.md Verification Plan (Traversal)
  **Acceptance:** Only paths neutralizing the CAS root are rejected.
- [x] Implement `//` UNC rejection in GC path.
  **Maps to:** design.md Verification Plan (UNC Paths)
  **Acceptance:** Cycle reports ABORTED and deleted candidates == 0.
- [x] Implement safety-governed parity fixture.
  **Maps to:** read-sources spec (Safety-governed malformed inputs — parity) + cas-garbage-collection corresponding scenario + design.md § JSON Strictness and Unknown-Field Handling
  **Acceptance:** Shared fixture with `{"projectRoot":123}` / `{}` / `{"projectRoot":"//x"}` rejected by both parsers; a separate fixture `{"projectRoot":"/valid","unknown":"x"}` demonstrates the documented divergence (scan rejects, GC accepts) and is not a failure.

### Phase 3 — Timestamp & cross-cutting (ViewCleanupServiceTest)
- [x] Implement timestamp fallback fixtures:
    - Recent dir + garbage timestamp -> Retained (not eligible).
    - Old dir + garbage timestamp -> Eligible for cleanup.
  **Maps to:** design.md Verification Plan (Timestamps)
  **Acceptance:** No `DateTimeParseException` escapes; cleanup decision driven by fallback age.
- [x] Verify `ProjectRootValidation` contract parity.
  **Maps to:** design.md § JSON Strictness and Unknown-Field Handling + read-sources spec (Safety-governed malformed inputs — parity)
  **Acceptance:** Shared predicate used by both services, or duplication documented.

### Phase 4 — Closeout
- [x] Verify `roadmap.md:227` already names this item. Upon archive, advance pointer to the next unchecked roadmap item.
  **Maps to:** roadmap.md
  **Acceptance:** roadmap pointer verified.
- [x] Sync specs via `openspec sync-specs` workflow.
  **Maps to:** read-sources spec + cas-garbage-collection spec
  **Acceptance:** sync successful.
- [x] Run `openspec validate <change> --strict` (or note CLI unavailable).
  **Maps to:** openspec validation
  **Acceptance:** `openspec validate <change> --strict` passes.
- [x] Execute `./gradlew test integrationTest` as implementation-phase acceptance.
  **Maps to:** Quality Gate
  **Acceptance:** `./gradlew test integrationTest` passes.
