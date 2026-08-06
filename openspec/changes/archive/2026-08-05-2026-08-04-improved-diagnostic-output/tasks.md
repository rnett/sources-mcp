# Tasks: Improved Diagnostic Output

## Phase 0. Precondition Checks

- [x] 0.1 Verify `kotlin-sdk-testing` (the integration-test harness) exposes `structuredContent` on `CallToolResult` and supports asserting it through the MCP protocol negotiation; record the exact assertion surface for Phase 6.
- [x] 0.2 Confirm against the ORT 83.0.1 downloader sources that the no-source markers are exactly the suppressed messages "No VCS URL provided for '<id>'." (with ecosystem hint suffix) and "No source artifact URL provided.", and that the top-level message is the generic wrapper "Download failed for '<id>'."; pin these strings in the classifier unit tests.
- [x] 0.3 Grep all `StalenessCheck(` construction sites and tests to size the `error` field removal.
- [x] 0.4 Grep `CallToolResult(` in `src/main` to enforce a single error-result construction point in `ToolErrors.kt`.

## Phase 1. Core Structured Error Contract

- [x] 1.1 Extend ToolErrors.kt: ErrorCodes registry (NO_ARGUMENTS, PROJECT_ROOT_BLANK, PROJECT_ROOT_TOO_LONG, PROJECT_ROOT_NOT_ABSOLUTE, PROJECT_ROOT_UNC_UNSUPPORTED, INTERNAL_ERROR, SERVER_BUSY, PROJECT_ROOT_NOT_FOUND, PROJECT_ROOT_NOT_DIRECTORY, PROJECT_ROOT_NO_SUPPORTED_PROJECTS, ANALYSIS_FAILED); the normative HINTS table keyed by code (exact texts per the Structured Error Response Contract); the reason-phrase mapping (NO_SOURCE_AVAILABLE/DOWNLOAD_FAILED/INTERNAL); ToolError(code, message, hint) always pulling the hint from HINTS; the shared exhaustive toolErrorFor(Throwable) mapping over the sealed failure hierarchy; and errorResult(ToolError) building CallToolResult directly with exactly one TextContent rendered Error: <message>\nHint: <hint> and structuredContent = {"status":"error","errorCode","message","hint"}.
- [x] 1.2 Add typed `ServerBusyException` replacing `IOException(BARRIER_BUSY_MESSAGE)` at the barrier (`SourcesViewService.kt:148-151`); map to `SERVER_BUSY`.
- [x] 1.3 Add typed ProjectAnalysisFailedException with the fixed client message "Dependency analysis failed." replacing the ORT-issues RuntimeException in DependencyAnalyzer; log the ORT issues text server-side at the throw site; map to ANALYSIS_FAILED.
- [x] 1.4 Convert ProjectRootValidationException and ProjectAnalysisException to sealed hierarchies with fixed-message subtypes at their existing throw sites (ProjectRootValidation.kt, DependencyAnalyzer.kt).
- [x] 1.5 Rewire the three catch chains (sync_dependencies, check_dependencies, read_dependency_sources): catch (CancellationException) { throw e } first (Invariant #25), then the shared toolErrorFor mapping, then generic catch (Exception) → INTERNAL_ERROR keeping each tool's existing fixed fallback message; add the NO_ARGUMENTS/PROJECT_ROOT_BLANK pre-checks to read_dependency_sources for parity with sync/check; route all error results through errorResult(ToolError).

## Phase 2. Partial-Failure Surfacing (sync/check/read)

- [x] 2.1 Add DependencyFailureReason enum and FailedDependency(id, reason) in ViewModels.kt; change ViewManifest.failedDependencies and StalenessCheck.failedDependencies to List<FailedDependency>; in DependencySourcesDownloader wrap ORT DownloadException at the download boundary into typed NoSourceAvailableException/DownloadFailedException using the bounded suppressed-message prefix rule (NO_SOURCE_AVAILABLE iff the transitively collected suppressed messages are non-empty and all start with "No VCS URL provided for " or "No source artifact URL provided"); update the download-stage per-dependency catch to record reasons (NoSourceAvailableException → NO_SOURCE_AVAILABLE, DownloadFailedException → DOWNLOAD_FAILED, other → INTERNAL; CancellationException and LockAcquisitionException rethrown). Old-format manifests become unreadable — accepted (bootstrapping project).
- [x] 2.2 Update the `sync_dependencies`/`read_dependency_sources` success renderers: append a `failedDependencies:` block (`- Maven:group:name:1.0 — no source available`) and set success `structuredContent {"status":"success","failedDependencies":[{"id":"<id>","reason":"<REASON>"}]}`; keep `isError=false` for partial failures.
- [x] 2.3 Update `check_dependencies`: render failed-dependency entries with reason phrases; when `viewExists:false` and the requested scope set is non-empty, append to the success output (same single `TextContent`, keeping `isError=false`), after a blank line as the final line, exactly `Hint: No view synced for scopes [<scopes>]; call sync_dependencies with the same scopes first.`, where `<scopes>` is the requested set sorted with the same case-sensitive natural ordering as the `scopes` field and joined with `", "`, each scope value rendered verbatim (no escaping — scope text containing `,`, `[`, or `]` appears verbatim inside the brackets); append nothing when the requested scope set is empty (absent argument or empty array); test the one-scope, multi-scope (asserting sorted `", "` rendering from an unsorted request), delimiter-bearing scope value, and zero-scopes-no-hint cases.
- [x] 2.4 Convert the materialize/link stage to per-dependency partial failure: wrap each plan's materializeArtifact + manifestDependency in the existing per-plan async with CancellationException rethrow first, any other failure recording FailedDependency(id, INTERNAL) and best-effort deleting the failed dependency's partial link directory; keep every non-per-dependency stage terminal.
- [x] 2.5 Document metadata-only packages as silent successes (no code change): they sync with an empty source directory and never appear in failedDependencies.

## Phase 3. Remove Dead `StalenessCheck.error` Output

- [x] 3.1 Remove `StalenessCheck.error` (`ViewModels.kt:75`) and its `error:` render block in `check_dependencies` (`SyncCheckTools.kt:208-211`); update all construction sites and tests.

## Phase 4. Tool-Description / Docs / Skill Parity

- [x] 4.1 Update tool descriptions (`SyncCheckTools`, `ReadSourcesTools`), `src/main/skills/read-dependency-sources/SKILL.md`, and `docs/tools/two-tool-workflow.md` for the structured error contract, hints, and the `failedDependencies:` block.
- [x] 4.2 Extend the metadata-parity test `ReadSourcesToolsTest.metadataAndSkillDiscloseTheSameMaterializingContract` for the new contract wording.
- [x] 4.3 Note: `:updateToolsList` is a NO-OP placeholder — do not depend on it.

## Phase 5. Roadmap Accuracy

- [x] 5.1 Refresh the stale `roadmap.md` header status line (claims only Phases 0/1/2a/2b complete though Phase 3 items 1+3 and Phase 4 items 2+3 are COMPLETE) and rewrite the "Recommended Next OpenSpec Proposal" section.

## Phase 6. Verification

- [x] 6.1 Update `SourcesMcpServerProtocolIntegrationTest`: assert the two-line `Error: …\nHint: …` rendering and `structuredContent.errorCode` for error scenarios.
- [x] 6.2 Update `ReadSourcesToolsTest.orderedProjectRootValidationRejectsBeforeServiceInvocation`, `SyncCheckToolsTest`, `SourcesViewServiceTest`, and `ViewModelsTest` for the new contract and model changes. Note: includes updating `SyncCheckToolsTest.analyzerPreconditionFailuresRemainActionableAndPathFree` (constructs `ProjectAnalysisException(message)` directly — must move to the sealed subtypes), all two-line rendering assertions, `SourcesViewServiceTest.testBarrierAcquisitionFailureIsSanitized` (`IOException` → `ServerBusyException`), and a materialize-stage partial-failure test.
- [x] 6.3 Add unit tests: ToolErrors mapping table (every typed exception → code → exact message/hint triple), hint-table completeness (every ErrorCodes constant has a nonblank path-free hint), reason-phrase exhaustiveness, the suppressed-message classifier (all-absent → NO_SOURCE_AVAILABLE; mixed → DOWNLOAD_FAILED; empty → DOWNLOAD_FAILED; nested suppressed), per-tool partial-failure rendering for all three reasons, SERVER_BUSY mapping, and NO_ARGUMENTS/PROJECT_ROOT_BLANK pre-checks for all three tools.
- [x] 6.4 Add an integration test for a protocol-level `structuredContent` round-trip per tool.
- [x] 6.5 Run `./gradlew test integrationTest` (both, per project guidelines).
