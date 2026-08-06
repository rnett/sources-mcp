## MODIFIED Requirements

### Requirement: Handle invalid input and execution failures safely

The tool SHALL use schema or parameter errors for invalid inputs where supported. Before validation, a missing arguments object SHALL return the `NO_ARGUMENTS` error and an absent or blank `projectRoot` SHALL return the `PROJECT_ROOT_BLANK` error, matching the pre-checks of `sync_dependencies` and `check_dependencies`. Ordered validation SHALL produce the exact path-free messages specified above, with length taking precedence over absoluteness and absoluteness taking precedence over UNC detection. Execution failures SHALL return `isError=true` following the Structured Error Response Contract: exactly one `TextContent` rendered `Error: <message>\nHint: <hint>` plus `structuredContent` carrying `status: "error"`, a compile-time `errorCode` mapped by exception type through the shared exhaustive typed-failure mapping, the bare `message`, and the registry `hint`. Messages SHALL be actionable and SHALL NOT contain absolute filesystem paths. Every other execution failure SHALL map to `INTERNAL_ERROR` with the tool's existing fixed fallback message (`Unable to prepare dependency sources. Check server logs for details and retry.`). When synchronization succeeds but some dependencies failed to materialize, the result SHALL keep `isError=false` and follow the Partial Sync Failure Reporting contract: a `failedDependencies:` block appended to the success output plus success `structuredContent`. The tool SHALL rethrow coroutine cancellation and SHALL not invoke subprocesses directly or block coroutine threads with `runBlocking`.

#### Scenario: Ordered root validation rejects unsafe input
- **WHEN** a client supplies a 4097-character root, a relative root, a UNC root beginning `\\` or `//`, or another UNC root
- **THEN** the tool returns `isError=true` with respectively `Error: projectRoot exceeds 4096 characters`, `Error: projectRoot must be an absolute path`, or `Error: projectRoot must be a local path (UNC paths are not supported)`, each with a `Hint:` line and the matching `errorCode` (`PROJECT_ROOT_TOO_LONG` / `PROJECT_ROOT_NOT_ABSOLUTE` / `PROJECT_ROOT_UNC_UNSUPPORTED`) in `structuredContent`, without an exception, path disclosure, filesystem access, or synchronization call

#### Scenario: Missing or blank projectRoot is rejected before validation
- **WHEN** the tool is called with no arguments object, or with an arguments object whose `projectRoot` is absent or blank
- **THEN** the tool returns `isError=true` with respectively `Error: No arguments provided.` (errorCode `NO_ARGUMENTS`) or `Error: 'projectRoot' is required and must not be blank.` (errorCode `PROJECT_ROOT_BLANK`), each with its registry `Hint:` line, without an exception, path disclosure, filesystem access, or synchronization call

#### Scenario: Valid local absolute root passes validation
- **WHEN** a client supplies a valid nonblank absolute local root within the length limit
- **THEN** validation succeeds and the tool may invoke synchronization

#### Scenario: Service failure is sanitized
- **WHEN** synchronization or view reuse fails with an exception whose message contains an absolute filesystem path
- **THEN** the tool returns `isError=true` with the actionable sanitized message rendered with the `Error: ` prefix and a `Hint:` line, `structuredContent` `errorCode` `INTERNAL_ERROR`, and the absolute path omitted

#### Scenario: Cancellation propagates
- **WHEN** the coroutine running the tool is cancelled during validation or synchronization
- **THEN** cancellation propagates to the caller rather than being converted into a normal execution failure

#### Scenario: Partially failed read is a success result
- **WHEN** synchronization completes successfully with some dependencies failed to materialize
- **THEN** the tool returns `isError=false` with a `failedDependencies:` block (e.g., `- Maven:group:name:1.0 — no source available`) and `structuredContent` status `success` carrying the failed dependencies
