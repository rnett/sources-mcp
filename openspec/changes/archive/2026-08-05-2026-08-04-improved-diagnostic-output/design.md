# Design: Improved Diagnostic Output

## Scope & Design Intent

Roadmap Phase 4 item 4 requires structured error responses from tools with clear recovery hints (e.g., "Package X failed to download: no source available", "Dependency Y not found in scope Z"). Today `sync_dependencies` and `check_dependencies` render errors as `Error: <bare message>` and `read_dependency_sources` renders the bare message with no prefix; none of the three returns a recovery hint or a machine-readable payload, and error classes (validation vs. server busy vs. internal) are indistinguishable to an LLM client. Partial failures already flow through `downloadAndLinkDependencies`, which records failed coordinates in `ViewManifest.failedDependencies` (`List<String>`, `ViewModels.kt:27`), but reasons are discarded and never surfaced. `StalenessCheck.error` (`ViewModels.kt:75`) is never populated — dead output rendered as an `error:` block in `check_dependencies` (`SyncCheckTools.kt:208-211`). The MCP SDK 0.13.0 `CallToolResult` supports `structuredContent: JsonObject?` (verified from dependency sources); no `outputSchema` is declared.

Non-goals (explicitly out of scope):
- No per-dependency lookup tool: the "Dependency Y not found in scope Z" example is served by the documented interpretive default — `failedDependencies` entries for not-materialized deps plus a scope-mismatch hint on `check_dependencies`.
- No `outputSchema` on tools; the error contract rides on `structuredContent` only.
- No change to the exact path-free validation/analyzer messages; only rendering (`Error: ` prefix + `Hint: ` line) and error-code mapping change.
- No modification of `openspec/specs/`; the delta specs live only inside the change directory.
- No `roadmap.md` edits in this change; roadmap accuracy is an implementation task.
- No regex/text parsing of dynamic error text; codes are mapped by exception type only.

## Capability Delta Target

Deltas in three existing capabilities:
- `dependency-analysis` — two ADDED requirements (`Structured Error Response Contract`, `Partial Sync Failure Reporting`) and two MODIFIED requirements (`Path-Free Error Surface for sync_dependencies`, `Scope-Aware Check Result Rendering`). `Handle Analysis Failures` is preserved verbatim as an anchor: its text remains valid, and analysis failures gain typed mapping at the tool surface through the MODIFIED `Path-Free Error Surface for sync_dependencies` (`ANALYSIS_FAILED`).
- `read-sources` — one MODIFIED requirement (`Handle invalid input and execution failures safely`).
- `mcp-server-bootstrap` — one MODIFIED requirement (`Server registers and serves tools over stdio`).

## Decision 1: Structured Error Contract (two-line rendering + structuredContent)

Every tool error returns `isError=true` with exactly ONE `TextContent` whose text is rendered exactly:

```
Error: <message>
Hint: <hint>
```

plus `structuredContent = {"status":"error","errorCode":"<CODE>","message":"<message>","hint":"<hint>"}`. The MCP SDK 0.13.0 `CallToolResult` supports `structuredContent: JsonObject?` (verified from dependency sources); no `outputSchema` is declared on any tool. Because the SDK's `.error()` helper does not carry `structuredContent`, error results are built directly in `ToolErrors.kt`. Only dependency coordinates and scope names may be interpolated into client-visible messages (Invariant #24 path-free). `CancellationException` SHALL be rethrown before any error mapping (Invariant #25).

## Decision 2: Compile-Time `ErrorCodes` Registry Mapped by Exception Type

Error codes are compile-time constants in an `ErrorCodes` registry in `ToolErrors.kt`, mapped by exception TYPE through a single shared exhaustive mapping over the sealed failure hierarchy — never by parsing dynamic text. The registry gives clients a stable, machine-readable classification of every failure: validation, analyzer precondition, server busy, analysis failure, or internal. Mapping by type (rather than string-matching messages) keeps the contract robust to message wording and avoids fragile text parsing.

`NO_ARGUMENTS` and `PROJECT_ROOT_BLANK` are split and both survive, disjoint: `NO_ARGUMENTS` = no arguments object at all, message `No arguments provided.`; `PROJECT_ROOT_BLANK` = arguments present but `projectRoot` absent or blank, message `'projectRoot' is required and must not be blank.`; a non-string `projectRoot` value maps to `INTERNAL_ERROR`. `read_dependency_sources` gains both pre-checks for parity with `sync_dependencies` and `check_dependencies` (the read-tool pre-check parity fix).

## Decision 3: Shared Code Registry

Shared codes (used by all three tools): `NO_ARGUMENTS`, `PROJECT_ROOT_BLANK`, `PROJECT_ROOT_TOO_LONG`, `PROJECT_ROOT_NOT_ABSOLUTE`, `PROJECT_ROOT_UNC_UNSUPPORTED`, `INTERNAL_ERROR` (keeps each tool's existing fixed fallback message), `SERVER_BUSY` (barrier). Sync/read codes: `PROJECT_ROOT_NOT_FOUND`, `PROJECT_ROOT_NOT_DIRECTORY`, `PROJECT_ROOT_NO_SUPPORTED_PROJECTS`, `ANALYSIS_FAILED`.

The normative hint table (from the Structured Error Response Contract) defines exactly one static, path-free hint per code:

| ErrorCode | Hint |
| --- | --- |
| `NO_ARGUMENTS` | `Call the tool again with a JSON arguments object that includes 'projectRoot'.` |
| `PROJECT_ROOT_BLANK` | `Pass 'projectRoot' as a nonblank string containing an absolute local path.` |
| `PROJECT_ROOT_TOO_LONG` | `Shorten 'projectRoot' to at most 4096 characters and retry.` |
| `PROJECT_ROOT_NOT_ABSOLUTE` | `Pass an absolute path for 'projectRoot', starting with '/' on Unix or a drive letter such as 'C:' on Windows, then retry.` |
| `PROJECT_ROOT_UNC_UNSUPPORTED` | `Use a local directory instead of a UNC share; map the share to a drive letter or local path first.` |
| `PROJECT_ROOT_NOT_FOUND` | `Check that the path exists on the machine running the server and points at the project root.` |
| `PROJECT_ROOT_NOT_DIRECTORY` | `Point 'projectRoot' at the project's directory, not at a file.` |
| `PROJECT_ROOT_NO_SUPPORTED_PROJECTS` | `Ensure the directory contains a supported dependency manifest (e.g. build.gradle(.kts), pom.xml, package-lock.json, Cargo.lock) and retry.` |
| `ANALYSIS_FAILED` | `Dependency resolution reported errors. See the server logs for the analysis issues, fix the project's dependency configuration, and retry.` |
| `SERVER_BUSY` | `Wait a few seconds and retry the same call.` |
| `INTERNAL_ERROR` | `This is an unexpected server-side failure. Retry the call; if it persists, check the server logs.` |

Two typed exceptions replace the previously indistinguishable failures:
- `ServerBusyException` replaces `IOException(BARRIER_BUSY_MESSAGE)` (the barrier path in `SourcesViewService.kt:148-151`), mapping to `SERVER_BUSY`.
- `ProjectAnalysisFailedException` replaces the ORT-issues `RuntimeException` in `DependencyAnalyzer`, with ORT-generated text staying server-side, mapping to `ANALYSIS_FAILED`.

## Decision 4: Roadmap Examples — Success-Path Partial-Failure Reporting

(1) "Package X failed to download: no source available" → `sync_dependencies`/`read_dependency_sources` SUCCESS result (`isError=false`) appends a `failedDependencies:` block (`- Maven:group:name:1.0 — no source available`) and `structuredContent {"status":"success","failedDependencies":[{"id":"Maven:group:name:1.0","reason":"NO_SOURCE_AVAILABLE"}]}`.

(2) "Dependency Y not found in scope Z" → (a) `failedDependencies` entries for not-materialized deps, and (b) `check_dependencies` with `viewExists:false` + requested scopes adds the hint `Hint: No view synced for scopes [<scopes>]; call sync_dependencies with the same scopes first.` This is the documented interpretive default — no per-dependency lookup tool exists.

## Decision 5: Partial Failure Semantics and Manifest Change

A partially-failed sync keeps `isError=false`: execution succeeded; result quality is conveyed via `failedDependencies`. `ViewManifest.failedDependencies` becomes `List<FailedDependency(id, reason)>`; `reason` is the closed enum `NO_SOURCE_AVAILABLE` / `DOWNLOAD_FAILED` / `INTERNAL`. At the ORT downloader boundary, an ORT `DownloadException` is converted into the typed `NoSourceAvailableException` or `DownloadFailedException` using the bounded suppressed-message prefix rule: `NO_SOURCE_AVAILABLE` iff the transitively collected suppressed-message set is non-empty and every message starts with `No VCS URL provided for ` or `No source artifact URL provided`; every other `DownloadException` maps to `DOWNLOAD_FAILED`. The reason is captured in the download-stage per-dependency catch (currently `SourcesViewService.kt:287-290` records bare coordinates). The materialize/link stage is also converted to per-dependency partial capture: a failure there records reason `INTERNAL` and removes the failed dependency's partial link state on a best-effort basis. Metadata-only packages remain silent successes: an empty source directory is materialized and they never appear in `failedDependencies`. Reason-to-phrase rendering is owned by the tool layer via a shared exhaustive mapping; the service layer returns `FailedDependency` records only. `StalenessCheck.failedDependencies` becomes `List<FailedDependency>`, the in-memory record mirroring the manifest. Old-format manifests (plain coordinate strings) become unreadable — accepted for the bootstrapping project.

## Decision 6: Remove Dead `StalenessCheck.error` Output

`StalenessCheck.error` (`ViewModels.kt:75`) is never populated — dead output. It is removed along with its `error:` render block in `check_dependencies` (`SyncCheckTools.kt:208-211`). `check_dependencies` also adopts the reason-phrase format for `failedDependencies` entries and gains the scope-mismatch hint (Decision 4).

## Decision 7: Spec Delta Shape

Deltas per the Capability Delta Target. MODIFIED requirement blocks restate the full current requirement text (verbatim anchors from `openspec/specs/`) edited for the new behavior; ADDED requirements define the structured error contract and partial-failure reporting. `Handle Analysis Failures` is preserved verbatim (anchor only).

## Service & Test Changes (Architecture)

- **`ToolErrors.kt`** — `ErrorCodes` registry, `ToolError(code, message, hint)`, `errorResult(ToolError)` building `CallToolResult` directly (the SDK `.error()` helper lacks `structuredContent`).
- **`SyncCheckTools.kt` / `ReadSourcesTools.kt`** — rewire the three catch chains (typed mapping; `CancellationException` rethrow first per Invariant #25; generic catch → `INTERNAL_ERROR` with each tool's existing fixed fallback message); unified two-line rendering; structuredContent on error and partial-success results; `error:` block removed from `check_dependencies`.
- **`SourcesViewService.kt`** — `ServerBusyException`; `FailedDependency(id, reason)` capture in the per-dependency catch of `downloadAndLinkDependencies`.
- **`ProjectRootValidation.kt`** — `ProjectRootValidationException` converted to a sealed hierarchy with fixed-message subtypes.
- **`DependencySourcesDownloader.kt`** — typed boundary exceptions (`NoSourceAvailableException` / `DownloadFailedException`) with the bounded suppressed-message classifier.
- **`ReadSourcesTools.kt`** — `NO_ARGUMENTS`/`PROJECT_ROOT_BLANK` pre-checks for parity with sync/check.
- **`ViewModels.kt`** — `ViewManifest.failedDependencies: List<FailedDependency>`; `StalenessCheck.failedDependencies: List<FailedDependency>` (in-memory record mirroring the manifest); `StalenessCheck.error` removed.
- **`DependencyAnalyzer.kt`** — `ProjectAnalysisFailedException` (replaces the ORT-issues `RuntimeException`; ORT text stays server-side).
- **Docs/metadata** — tool descriptions, `src/main/skills/read-dependency-sources/SKILL.md`, `docs/tools/two-tool-workflow.md` parity updates; extend `ReadSourcesToolsTest.metadataAndSkillDiscloseTheSameMaterializingContract`; `:updateToolsList` is a NO-OP placeholder (do not depend on it).
- **Tests** — see Verification Plan.

## Verification Plan

- Unit: `ToolErrors` mapping table (exception type → code → message/hint); per-tool partial-failure rendering; `SERVER_BUSY` mapping.
- Unit updates: `ReadSourcesToolsTest.orderedProjectRootValidationRejectsBeforeServiceInvocation`, `SyncCheckToolsTest`, `SourcesViewServiceTest`, `ViewModelsTest` (manifest round-trip with `FailedDependency`, `StalenessCheck.error` removal).
- Integration: `SourcesMcpServerProtocolIntegrationTest` asserts the two-line `Error: …\nHint: …` rendering and `structuredContent.errorCode`; a new protocol-level structuredContent round-trip per tool.
- Final gate: `./gradlew test integrationTest` (both, per project guidelines). `:updateToolsList` is not depended on.

## Risks / Trade-offs

- [Structured payload requires direct `CallToolResult` construction] -> centralized in `errorResult(ToolError)` in `ToolErrors.kt`, giving a single construction point enforced by a Phase 0 grep.
- [Old-format manifests become unreadable] -> accepted for the bootstrapping project; no backward-compatibility requirement exists.
- [Hints are per-code static text] -> the shared registry defines them at compile time; only the scope-mismatch hint interpolates the requested scopes.
- [Error codes must never come from parsing dynamic text] -> mapping is by exception type only, so message wording stays free to evolve without breaking classification.
- [No-source markers are tied to the ORT downloader version] -> Prefix set pinned to ORT 83.0.1; classifier unit tests fail loudly if an ORT upgrade rewords the no-source markers.
- [`read_dependency_sources` error text gains the `Error: ` prefix] -> a deliberate client-visible formatting unification with the other two tools.
