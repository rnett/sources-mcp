# Tasks: Error Message Sanitization

- [x] **T1. Confirm Existing Contracts** — Record the current `sync_dependencies` path-bearing leak chain (`DependencyAnalyzer.kt:65-66,78` → `SyncCheckTools.kt:129-133`), the `extractProjectRoot` duplicate-validation behavior (`SyncCheckTools.kt:24-32`, relative-root acceptance, double `Error: Error:` prefix), the missing `CancellationException` rethrow in the `sync_dependencies` catch chain (Invariant #25), the shared `validateProjectRoot` ordered contract in `ProjectRootValidation.kt`, and the `ReadSourcesTools` private `errorResult` / `check_dependencies` generic-catch conventions.

- [x] **T2. Analyzer Root-Cause Fixes** (`DependencyAnalyzer.kt`)
  - [x] **T2.1** Add an slf4j logger to `DependencyAnalyzer` (currently none).
  - [x] **T2.2** Define `internal class ProjectAnalysisException(message: String) : IllegalArgumentException(message)` and convert the three precondition throw sites (lines 65-66, 78) to it with the exact path-free messages `projectRoot does not exist`, `projectRoot is not a directory`, `projectRoot contains no supported projects`. KDoc documents the exact-message/path-free contract and that full paths are logged server-side only. Signature and the `:96` `RuntimeException` stay unchanged.
  - [x] **T2.3** Warn-log the absolute `projectRoot` server-side immediately before each precondition throw.
  - [x] **T2.4** Extend `DependencyAnalyzerTest`: assert the exact message and the absence of the absolute path for all three precondition failures, and use a logback `ListAppender<ILoggingEvent>` attached to the `DependencyAnalyzer` logger to assert a WARN event containing the full absolute path for each failure.

- [x] **T3. Tool Boundary Unification**
  - [x] **T3.1** Create `ToolErrors.kt` with `internal fun errorResult(message: String): CallToolResult`; migrate `ReadSourcesTools` from its private `errorResult` to the shared one (no behavior change).
  - [x] **T3.2** Route all `check_dependencies` error results through the shared `errorResult` (the inline `CallToolResult` constructions in `SyncCheckTools.kt` for no-arguments ~line 180, blank ~line 187, validation ~line 197, and generic ~line 239), preserving its `Error: ` prefix behavior.
  - [x] **T3.3** Delete `extractProjectRoot` from `SyncCheckTools`; `sync_dependencies` adopts the `check_dependencies` structure: blank/`'projectRoot' is required and must not be blank.` check → `validateProjectRoot` with `catch (e: ProjectRootValidationException)` → `Error: ${e.message}`. Relative and UNC roots are rejected; no `toAbsolutePath()` resolution.
  - [x] **T3.4** Rewrite the `sync_dependencies` catch chain per D4: `catch (e: CancellationException) { throw e }` → `catch (e: ProjectAnalysisException)` pass-through (`Error: ${e.message}` + server-side warn log with full `projectRoot`) → generic `catch (e: Exception)` (existing error log + fixed generic message rendered as `Error: Internal error while syncing dependencies. Check server logs for details.`, bare value `Internal error while syncing dependencies. Check server logs for details.`).
  - [x] **T3.5** Route all `sync_dependencies` error results through the shared `errorResult`; rewrite the tool description and `projectRoot` schema description to state the validation contract like `check_dependencies`.

- [x] **T4. Tool Unit Tests** — new `SyncCheckToolsTest.kt` with a mocked `SourcesViewService` (mirroring `ReadSourcesToolsTest`): ordered validation rejects 4097-char / relative / UNC roots with the rendered `Error: `-prefixed validation messages (`Error: projectRoot exceeds 4096 characters` / `Error: projectRoot must be an absolute path` / `Error: projectRoot must be a local path (UNC paths are not supported)`) and zero service invocation (`coVerify(exactly = 0)`); analyzer precondition failures pass through with `isError=true` and rendered text `Error: projectRoot does not exist` / `Error: projectRoot is not a directory` / `Error: projectRoot contains no supported projects` (bare exception-message values are asserted at the exception level in T2.4); a generic service failure whose message contains an absolute path returns `isError=true` with the rendered `Error: Internal error while syncing dependencies. Check server logs for details.` and no path in the rendered output; `CancellationException` from the service propagates to the caller. Use Power Assert and avoid overly nested assertions.

- [x] **T5. Integration Tests** — extend `SourcesMcpServerProtocolIntegrationTest`: `sync_dependencies` with a non-existent root → `isError=true` with rendered text exactly `Error: projectRoot does not exist` and the supplied path absent from the response; a manifest-less directory → `Error: projectRoot contains no supported projects`; a relative root → `Error: projectRoot must be an absolute path`. (Bare message values are asserted at the exception level in T2.4.) Existing integration tests keep passing (invariant #26 — no service constructor signature changes).

- [x] **T6. Docs/Skill**
  - [x] **T6.1** Update `docs/tools/two-tool-workflow.md`: the `sync_dependencies` section gains the validation contract and path-free error behavior sentence.
  - [x] **T6.2** Run `./gradlew :updateToolsList` (mandated after tool metadata changes).
  - [x] **T6.3** Verify `src/main/skills/read-dependency-sources/SKILL.md` — no change expected.

- [x] **T7. Final Gate**
  - [x] **T7.1** Run `./gradlew test integrationTest` (both, per `AGENTS.md`).
  - [x] **T7.2** Run `openspec validate 2026-08-04-error-message-sanitization --strict`.
  - [x] **T7.3** Mark `roadmap.md` Phase 4 item 3 (`Error message sanitization`) COMPLETE in the style of item 2.
