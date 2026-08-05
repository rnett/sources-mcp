## MODIFIED Requirements

### Requirement: Handle Analysis Failures

The system SHALL throw an informative exception if the dependency analysis fails to complete. Exception messages that can reach MCP clients SHALL NOT contain absolute filesystem paths (Invariant #24): project-root precondition failures SHALL use exact path-free messages, and full paths SHALL appear only in server-side log output.

#### Scenario: Invalid Project Root
- **WHEN** an empty directory or a non-existent path is provided as a project root
- **THEN** the system SHALL throw an `IllegalArgumentException` whose message contains no absolute filesystem path

#### Scenario: Non-existent root message is exact and path-free
- **WHEN** `analyzeDependencies` is called with a directory that does not exist
- **THEN** the exception message SHALL be exactly `projectRoot does not exist`, and the full path SHALL appear only in server-side log output

#### Scenario: Non-directory root message is exact and path-free
- **WHEN** `analyzeDependencies` is called with a path that exists but is not a directory
- **THEN** the exception message SHALL be exactly `projectRoot is not a directory`

### Requirement: Dependency Analysis Execution

The `DependencyAnalyzer` SHALL run the OSS Review Toolkit (ORT) Analyzer against a provided project directory and return an `OrtResult` representing the dependency graph. The analyzer MUST filter out the `Unmanaged` package manager from the available factories to ensure it only reports on explicitly supported ecosystems and accurately throws errors for empty or unsupported directories.

#### Scenario: Analyze Supported Project
- **WHEN** a valid project directory (e.g., Gradle, NPM) is analyzed
- **THEN** the analyzer returns an `OrtResult` containing the project metadata and dependency graph

#### Scenario: Analyze Unsupported or Empty Directory
- **WHEN** an empty directory or a directory without supported package manager manifests is analyzed
- **THEN** the analyzer throws an `IllegalArgumentException` with the exact path-free message `projectRoot contains no supported projects`; the full project root SHALL appear only in server-side log output

## ADDED Requirements

### Requirement: Path-Free Error Surface for sync_dependencies

The `sync_dependencies` tool SHALL validate `projectRoot` with the exact ordered contract shared with `read_dependency_sources` and `check_dependencies`:
1. `projectRoot exceeds 4096 characters` → error
2. `projectRoot must be an absolute path` → error
3. `projectRoot must be a local path (UNC paths are not supported)` → error

Validation is path-free (no filesystem access before validation); relative roots SHALL be rejected rather than resolved against the server working directory. Validation failures, blank/missing `projectRoot`, and analyzer precondition failures SHALL be returned to the client with `isError=true` as TextContent rendered as `Error: ` + the bare exception message — e.g., `Error: projectRoot exceeds 4096 characters`, `Error: projectRoot must be an absolute path`, `Error: projectRoot must be a local path (UNC paths are not supported)`, `Error: 'projectRoot' is required and must not be blank.`, `Error: projectRoot does not exist`, `Error: projectRoot is not a directory`, `Error: projectRoot contains no supported projects`. Every other execution failure SHALL return `isError=true` with the rendered text `Error: Internal error while syncing dependencies. Check server logs for details.` (bare exception message: `Internal error while syncing dependencies. Check server logs for details.`) and SHALL be logged server-side with full path context. `CancellationException` SHALL be rethrown before any error mapping (Invariant #25). No client-visible error message SHALL contain an absolute filesystem path.

#### Scenario: Ordered root validation rejects unsafe input
- **WHEN** `sync_dependencies` is called with a 4097-character root, a relative root, or a UNC root
- **THEN** the server returns `isError=true` with the corresponding rendered text (`Error: projectRoot exceeds 4096 characters` / `Error: projectRoot must be an absolute path` / `Error: projectRoot must be a local path (UNC paths are not supported)`), without disclosing the rejected path and without invoking synchronization

#### Scenario: Analyzer precondition failures remain actionable and path-free
- **WHEN** `sync_dependencies` is called with a non-existent root, a path that is a file, or a directory without supported package manager manifests
- **THEN** the server returns `isError=true` with respectively `Error: projectRoot does not exist`, `Error: projectRoot is not a directory`, or `Error: projectRoot contains no supported projects`, and the response contains no absolute filesystem path

#### Scenario: Service failure is sanitized
- **WHEN** synchronization fails with an exception whose message contains an absolute filesystem path
- **THEN** the server returns `isError=true` with the fixed generic message rendered as `Error: Internal error while syncing dependencies. Check server logs for details.`, the response contains no absolute path, and the full failure is logged server-side only

#### Scenario: Cancellation propagates
- **WHEN** the coroutine running `sync_dependencies` is cancelled during synchronization
- **THEN** the `CancellationException` propagates to the caller rather than being converted into an error result
