# Design: Error Message Sanitization

## Scope & Design Intent

Roadmap Phase 4 item 3 (Invariant #24 / Finding #22) requires that no absolute filesystem paths leak into MCP-facing exception messages. Today the verified leak chain is `DependencyAnalyzer.kt:65-66,78` throwing path-bearing `IllegalArgumentException`s (`Project root does not exist: $projectRoot`, `Project root is not a directory: $projectRoot`, `No supported projects found in $projectRoot`), and `sync_dependencies` (`SyncCheckTools.kt:129-133`) passing them unmodified to the client. `read_dependency_sources` and `check_dependencies` already sanitize via generic fixed-message catches.

Non-goals (explicitly out of scope):
- No regex-based path scrubbing of exception messages.
- No change to `read_dependency_sources` or `check_dependencies` client-visible behavior or their specs.
- No rewriting of ORT-generated analysis-issue text: the `DependencyAnalyzer.kt:96` `RuntimeException` stays, contained by generic fallbacks.
- No change to barrier/`LockAcquisitionException` sanitization.
- No unification of the per-tool `Error: ` prefix conventions.
- No `SourcesViewService` constructor changes.

## Capability Delta Target

`openspec/specs/dependency-analysis/spec.md`, `dependency-analysis` capability only; no new capability. Two MODIFIED requirements — `Handle Analysis Failures` and `Dependency Analysis Execution` (full requirement text restated) — and one ADDED requirement — `Path-Free Error Surface for sync_dependencies`.

## Decision 1: Sanitize at Root Cause, Enforced by Typed Contract (D1)

Sanitization happens at the throw site (the root cause), not by scrubbing strings at the boundary. The contract is enforced by a typed exception that the tool boundary recognizes explicitly — no regex path-scrubbing anywhere.

## Decision 2: `ProjectAnalysisException` in `DependencyAnalyzer` (D2)

A new internal exception type is defined in `DependencyAnalyzer.kt`:

```kotlin
internal class ProjectAnalysisException(message: String) : IllegalArgumentException(message)
```

The three analyzer precondition checks (`DependencyAnalyzer.kt:65-66,78`) throw it with exact path-free messages:
- `projectRoot does not exist`
- `projectRoot is not a directory`
- `projectRoot contains no supported projects`

KDoc contract: the messages are exact and path-free; full paths are logged server-side only. The `analyzeDependencies` signature and the `:96` `RuntimeException` (ORT analysis-issue reporting) are unchanged.

**Scenarios covered:**
- (a) `analyzeDependencies` on a non-existent directory → `projectRoot does not exist`, exact.
- (b) `analyzeDependencies` on a path that exists but is not a directory → `projectRoot is not a directory`, exact.
- (c) `analyzeDependencies` on an empty or unsupported directory → `projectRoot contains no supported projects`, exact.

## Decision 3: Consolidate `sync_dependencies` onto Shared `validateProjectRoot` (D3)

`extractProjectRoot` (`SyncCheckTools.kt:24-32`) is deleted. `sync_dependencies` adopts the `check_dependencies` structure: blank check → `validateProjectRoot` with `catch (e: ProjectRootValidationException)` → `Error: ${e.message}`. `validateProjectRoot` (`ProjectRootValidation.kt`) already implements the exact ordered contract used by `read_dependency_sources` and `check_dependencies`:
1. `projectRoot exceeds 4096 characters` → error
2. `projectRoot must be an absolute path` → error
3. `projectRoot must be a local path (UNC paths are not supported)` → error

Validation is path-free (no filesystem access before validation). Relative roots are rejected (`projectRoot must be an absolute path`) rather than resolved against the server working directory via `toAbsolutePath().normalize()`; UNC roots are rejected. This removes the duplicated validation, the different message wording, the relative-root acceptance, and the double `Error: Error:` prefix caused by the old messages already embedding `Error: `.

**Scenarios covered:**
- (a) 4097-character root → `projectRoot exceeds 4096 characters`, no sync invocation.
- (b) relative root → `projectRoot must be an absolute path`, no sync invocation.
- (c) UNC root (`\\server\share` or `//server/share`) → `projectRoot must be a local path (UNC paths are not supported)`, no sync invocation.

## Decision 4: Rewritten `sync_dependencies` Catch Chain (D4)

The execution catch chain becomes, in order:
1. `catch (e: CancellationException) { throw e }` — rethrow before any error mapping (Invariant #25; fixes the latent violation).
2. `catch (e: ProjectAnalysisException)` — pass-through: `Error: ${e.message}` with `isError=true`, plus a server-side warn log that includes the full `projectRoot` for diagnosability.
3. `catch (e: Exception)` — existing error log (full stack, including path context, server-side only) and the fixed generic message rendered as `Error: Internal error while syncing dependencies. Check server logs for details.` (bare value: `Internal error while syncing dependencies. Check server logs for details.`) with `isError=true`.

Since `ProjectAnalysisException` extends `IllegalArgumentException` but is caught before the generic `Exception` catch, ordering guarantees the analyzer's path-free precondition messages surface exactly, while every other failure — including ORT-generated analysis-issue `RuntimeException`s with potential paths — is contained by the generic fixed message.

## Decision 5: Server-Side Logging Retains Full Paths (D5)

`DependencyAnalyzer` currently has no logger; it gains an slf4j logger. Immediately before each of the three precondition throws, the absolute `projectRoot` is warn-logged server-side. The `SyncCheckTools` `ProjectAnalysisException` pass-through additionally logs the rejection with the full `projectRoot`. Full paths remain visible in server logs only, satisfying Invariant #24 ("Full paths may appear in server-side log output only") and Invariant #24's error-message sanitization rule.

## Decision 6: Capability Delta Target is `dependency-analysis` Only (D6)

No new capability is introduced; the delta lives entirely in `openspec/specs/dependency-analysis/spec.md`.

## Decision 7: Shared Error Construction in `ToolErrors.kt` (D7)

A new file `ToolErrors.kt` defines:

```kotlin
internal fun errorResult(message: String): CallToolResult
```

All three tools construct error results through it: `ReadSourcesTools` drops its private `errorResult` (no behavior change), and `SyncCheckTools` drops its inline `CallToolResult(...)` constructions. Per-tool `Error: ` prefix conventions stay as-is: `read_dependency_sources` renders the bare message, `sync_dependencies` and `check_dependencies` keep their `Error: ` prefixes.

## Service & Tool Changes (architecture)

- **`DependencyAnalyzer.kt`:** add slf4j logger; define `ProjectAnalysisException`; convert the three throw sites (lines 65-66, 78) to the exact path-free messages with warn-logged absolute paths; signature and the `:96` `RuntimeException` unchanged.
- **`SyncCheckTools.kt`:** delete `extractProjectRoot`; `sync_dependencies` adopts the `check_dependencies` structure (blank check → `validateProjectRoot` with `catch (ProjectRootValidationException)` → `Error: ${e.message}`); rewrite the catch chain per Decision 4; all error results via the shared `errorResult`; update the tool description and `projectRoot` schema description to state the contract like `check_dependencies`.
- **`ToolErrors.kt` (new):** `internal fun errorResult(message: String): CallToolResult`.
- **`ReadSourcesTools.kt`:** replace the private `errorResult` with the shared one; no behavior change.
- **`SourcesViewService.kt`:** untouched.
- **Docs:** `docs/tools/two-tool-workflow.md` `sync_dependencies` section gains the validation contract and path-free error behavior; run `:updateToolsList`; verify `src/main/skills/read-dependency-sources/SKILL.md` (no change expected).

## Verification Plan

### DependencyAnalyzerTest additions (T2.4; Power Assert; class-level test resources)

- Exact-message assertions for all three preconditions: `projectRoot does not exist`, `projectRoot is not a directory`, `projectRoot contains no supported projects` (the existing `testAnalyzeEmptyDirectory` / `testAnalyzeNonExistentDirectory` are extended to assert the exact message and the absence of the path in the message).
- Path-absence assertion: the thrown message never contains the absolute `tempDir`/root path.
- Logback `ListAppender` assertion: attaching a `ListAppender<ILoggingEvent>` to the `DependencyAnalyzer` logger captures a WARN event containing the full absolute path for each precondition failure.

### SyncCheckToolsTest (T4; new file, mocked `SourcesViewService` mirroring `ReadSourcesToolsTest`)

- Ordered validation rejects 4097-char / relative / UNC roots with the exact messages and zero service invocation (`coVerify(exactly = 0) { viewService.sync(any(), any(), any()) }`).
- Analyzer precondition pass-through: `viewService.sync` throws `ProjectAnalysisException("projectRoot does not exist")` → result `isError=true`, rendered `Error: projectRoot does not exist`, no path disclosure.
- Generic service failure carrying an absolute path → `isError=true` with the fixed generic message; the path is absent from the rendered output.
- `CancellationException` from the service propagates to the caller (`assertFailsWith<CancellationException>`).
- Power Assert; avoid overly nested assertions.

### SourcesMcpServerProtocolIntegrationTest extensions (T5)

- `sync_dependencies` with a non-existent root → `isError=true`, rendered exactly `Error: projectRoot does not exist`, response excludes the supplied path.
- `sync_dependencies` with a manifest-less directory → `isError=true`, rendered `Error: projectRoot contains no supported projects`.
- `sync_dependencies` with a relative root → `isError=true`, rendered `Error: projectRoot must be an absolute path`.
- Existing integration tests continue to pass (invariant #26 — no service constructor signature changes).

## Risks / Trade-offs

- [Path-bearing `IllegalArgumentException`s elsewhere] -> the typed `ProjectAnalysisException` is thrown only by the three analyzer precondition checks; any other `IllegalArgumentException` reaching the tool is contained by the generic fixed-message catch, which never forwards exception text.
- [Losing diagnosability by removing paths from client messages] -> full paths are warn-logged server-side immediately before each throw and on pass-through, so operators retain the needed context (Invariant #24).
- [The analyzer's `:96` `RuntimeException` may still embed paths] -> explicitly out of scope; it is contained by the generic fallback so no path reaches the client.
- [Relative roots were previously accepted by `sync_dependencies`] -> a deliberate behavioral tightening (D3): relative roots are rejected with `projectRoot must be an absolute path` instead of being resolved against the server working directory, aligning `sync_dependencies` with the other two tools.
