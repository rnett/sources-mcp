# Error Message Sanitization

## Why

Roadmap Phase 4 item 3 (Invariant #24 / Finding #22) requires that no absolute filesystem paths leak into MCP-facing exception messages; dependency identifiers or session-relative paths must be used instead. The verified leak chain is `DependencyAnalyzer.kt:65-66,78` throwing path-bearing `IllegalArgumentException`s (`Project root does not exist: $projectRoot`, `Project root is not a directory: $projectRoot`, `No supported projects found in $projectRoot`), and `sync_dependencies` passing them unmodified to the client (`SyncCheckTools.kt:129-133`). `read_dependency_sources` and `check_dependencies` already sanitize via generic fixed-message catches, leaving `sync_dependencies` the only tool that leaks absolute paths. The tool is also inconsistent: its private `extractProjectRoot` (`SyncCheckTools.kt:24-32`) duplicates validation with different messages, silently accepts relative roots via `toAbsolutePath().normalize()`, and produces a double `Error: Error:` prefix. Finally, its catch chain lacks a `CancellationException` rethrow, violating Invariant #25.

## What Changes

- `DependencyAnalyzer` gains an slf4j logger and a new internal exception type `ProjectAnalysisException(message: String) : IllegalArgumentException(message)`; its three precondition throw sites switch to exact path-free messages (`projectRoot does not exist`, `projectRoot is not a directory`, `projectRoot contains no supported projects`) with the absolute path warn-logged server-side only.
- `sync_dependencies` deletes `extractProjectRoot` and consolidates onto the shared `validateProjectRoot` (`ProjectRootValidation.kt`) with the exact ordered contract already used by `read_dependency_sources` and `check_dependencies`: length > 4096 → error; relative → error; UNC → error. Relative roots are rejected, not resolved against the server working directory.
- The `sync_dependencies` catch chain is rewritten: `CancellationException` rethrow (Invariant #25) → `ProjectAnalysisException` pass-through (`Error: ${e.message}` + server-side warn log with the full `projectRoot`) → generic catch (existing error log + fixed generic message rendered as `Error: Internal error while syncing dependencies. Check server logs for details.`).
- A new `ToolErrors.kt` provides the shared `internal fun errorResult(message: String): CallToolResult`; all three tools construct error results through it (`ReadSourcesTools` drops its private copy; `SyncCheckTools` drops its inline construction). Per-tool `Error: ` prefix conventions stay as-is.
- Tool metadata: the `sync_dependencies` tool description and `projectRoot` schema description state the validation contract like `check_dependencies`; `docs/tools/two-tool-workflow.md` gains the validation contract and path-free error behavior in its `sync_dependencies` section; `:updateToolsList` is run.

## Out of Scope

- No regex-based path scrubbing of exception messages.
- No change to `read_dependency_sources` or `check_dependencies` client-visible behavior or their specs.
- No rewriting of ORT-generated analysis-issue text: the `DependencyAnalyzer.kt:96` `RuntimeException` stays, contained by generic fallbacks.
- No change to barrier/`LockAcquisitionException` sanitization.
- No unification of the per-tool `Error: ` prefix conventions.
- No `SourcesViewService` constructor changes.

## Modified Capabilities

- `dependency-analysis`: two MODIFIED requirements — `Handle Analysis Failures` and `Dependency Analysis Execution` — and one ADDED requirement — `Path-Free Error Surface for sync_dependencies`. No new capability is introduced.

## Impact

- `src/main/kotlin/dev/rnett/sources/mcp/DependencyAnalyzer.kt` — slf4j logger, `ProjectAnalysisException`, three precondition throw sites converted to exact path-free messages with warn-logged absolute paths; signature and the `:96` `RuntimeException` unchanged.
- `src/main/kotlin/dev/rnett/sources/mcp/SyncCheckTools.kt` — `extractProjectRoot` deleted; `sync_dependencies` adopts the `check_dependencies` validation structure; catch chain per the design; error results via shared `errorResult`; tool description and `projectRoot` schema description updated.
- `src/main/kotlin/dev/rnett/sources/mcp/ToolErrors.kt` — new shared `errorResult(message: String): CallToolResult`.
- `src/main/kotlin/dev/rnett/sources/mcp/ReadSourcesTools.kt` — private `errorResult` replaced by the shared one (no behavior change).
- Tests — new `SyncCheckToolsTest.kt` (mocked `SourcesViewService`, mirroring `ReadSourcesToolsTest`), extended `DependencyAnalyzerTest.kt` (exact-message + path-absence assertions, logback `ListAppender` warn-event assertion), extended `SourcesMcpServerProtocolIntegrationTest.kt` (protocol-level sync error scenarios).
- `docs/tools/two-tool-workflow.md` — `sync_dependencies` section documents the validation contract and path-free error behavior.
- `roadmap.md` — Phase 4 item 3 marked COMPLETE at closeout.
- `:updateToolsList` run after tool metadata changes.
