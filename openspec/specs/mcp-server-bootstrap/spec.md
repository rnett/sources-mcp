# MCP Server Bootstrap Spec

## Purpose

The purpose of this capability is to provide a production-ready MCP server bootstrap that exposes dependency synchronization tools over the MCP protocol and manages server resources safely throughout its lifecycle.
## Requirements
### Requirement: Server registers and serves tools over stdio

The MCP server SHALL register `sync_dependencies`, `check_dependencies`, `read_dependency_sources`, and `show_active_config` as MCP tools and serve them over the configured stdio transport, making them discoverable and callable through the MCP protocol. The sync tool surface SHALL carry NO ORT field-mirror parameters (excludes/includes/packageManagerOptions/allowDynamicVersions etc.); ORT configuration is provided by the pass-through config files (owned by the `ort-configuration` capability), with optional validated sparse overrides `ortConfigFile`/`ortRepoConfigFile`. Tool descriptions SHALL state the auto-discovery paths (`.ort.yml`/`.ort.yaml`/`.ort/config.*` under the project root, `config.yml`/`config.yaml` under the ORT data dir, which honors `ORT_CONFIG_DIR`) and instruct callers to "use show_active_config to verify". Tool error responses SHALL carry the structured error payload: `isError=true` with exactly one `TextContent` rendered `Error: <message>\nHint: <hint>` and `structuredContent` containing `status: "error"`, `errorCode`, `message`, and `hint` (per the `dependency-analysis` Structured Error Response Contract).

#### Scenario: Tools are listed via protocol
- **WHEN** an MCP client connects and calls `listTools()`
- **THEN** the response includes `sync_dependencies`, `check_dependencies`, `read_dependency_sources`, and `show_active_config` tool definitions, with `read_dependency_sources` serializing `readOnlyHint=false`, `destructiveHint=true`, `idempotentHint=false`, and `openWorldHint=true`, and `show_active_config` serializing `readOnlyHint=true`.

#### Scenario: check_dependencies is callable via protocol
- **WHEN** an MCP client calls `callTool("check_dependencies", {"projectRoot": "<valid-path>"})`
- **THEN** the response is a non-error `CallToolResult` with Markdown content containing `viewExists`, `fresh`, and `currentDepHash` fields

#### Scenario: sync_dependencies is callable via protocol
- **WHEN** an MCP client calls `callTool("sync_dependencies", {"projectRoot": "<valid-path>", "scopes": ["main"]})`
- **THEN** the response is a non-error `CallToolResult` with Markdown content containing the session ID, dependency count, and view path

#### Scenario: read_dependency_sources is callable via protocol
- **WHEN** an MCP client calls `callTool("read_dependency_sources", {"projectRoot": "<valid-path>"})`
- **THEN** the response is a non-error `CallToolResult` with Markdown content containing `viewPath`, `sourcesRoot`, `sessionId`, `createdAt`, `depHash`, `dependencyCount`, `scopes`, and guidance that search/index is unavailable

#### Scenario: Sync tools expose no ORT field-mirror params
- **WHEN** an MCP client inspects the `sync_dependencies` / `check_dependencies` / `read_dependency_sources` input schemas
- **THEN** the schemas SHALL contain only `projectRoot`/`scopes`/`fresh`/`redownload` (plus optional `ortConfigFile`/`ortRepoConfigFile` where applicable) and SHALL NOT contain excludes/includes/packageManagerOptions or any other ORT field-mirror parameter.

#### Scenario: show_active_config is callable via protocol
- **WHEN** an MCP client calls `callTool("show_active_config", {"projectRoot": "<valid-path>"})`
- **THEN** the response is a non-error `CallToolResult` with Markdown content containing the active global/repo config files, sources, mtimes, env snapshot hash, warnings, effective analyzer summary, and cache key.

#### Scenario: Missing projectRoot returns error with structured payload
- **WHEN** an MCP client calls `callTool("check_dependencies", {})` or `callTool("show_active_config", {})` with an empty arguments object
- **THEN** the response is an error `CallToolResult` with `isError=true`, exactly one `TextContent` rendered `Error: 'projectRoot' is required and must not be blank.` followed by the `Hint:` line registered for `PROJECT_ROOT_BLANK`, and `structuredContent` with `status: "error"`, `errorCode` `PROJECT_ROOT_BLANK`, the bare message, and the hint.

#### Scenario: Error responses expose the structured payload over the protocol
- **WHEN** any registered tool returns an error result over the stdio transport
- **THEN** the client observes `isError=true` with the two-line `Error: <message>\nHint: <hint>` rendering and `structuredContent` carrying `status`, `errorCode`, `message`, and `hint`

#### Scenario: check_dependencies with scopes filters by scope
- **WHEN** an MCP client calls `callTool("check_dependencies", {"projectRoot": "<valid-path>", "scopes": ["compile"]})`
- **THEN** the response is a non-error `CallToolResult` with staleness information filtered to dependencies matching the `compile` scope

### Requirement: Cleanup scheduler lifecycle

The ViewCleanupService SHALL run a startup scan and periodic pruning of views older than 24 hours at a 60-minute interval, with the initial scan running asynchronously so it does not block server readiness.

#### Scenario: Cleanup runs in background after start

- **WHEN** `SourcesMcpServer.start()` is called
- **THEN** `ViewCleanupService` begins its cleanup cycle (scan + interval loop) as a background coroutine

#### Scenario: Cleanup does not block server readiness

- **WHEN** `SourcesMcpServer.start()` is called
- **THEN** the server becomes ready to serve MCP requests before the cleanup scan completes

#### Scenario: Server readiness is not blocked by slow cleanup scan

- **WHEN** `ViewCleanupService.start()` is called and the initial cleanup scan takes significant time (large views directory)
- **THEN** the `start()` call returns immediately and the server becomes ready to serve MCP requests before the scan completes

#### Scenario: Cleanup scheduler stops

- **WHEN** `SourcesMcpServer.stop()` is called
- **THEN** the cleanup scheduler coroutine is cancelled and stops processing

### Requirement: Graceful shutdown

The MCP server SHALL release resources cleanly when the JVM receives a shutdown signal, including closing the MCP server session and stopping the cleanup scheduler.

#### Scenario: JVM shutdown triggers cleanup

- **WHEN** the JVM process receives a shutdown signal (SIGTERM, Ctrl+C)
- **THEN** the shutdown hook calls `SourcesMcpServer.stop()`, which serializes on the initialization Mutex, closes the MCP server session, and stops the cleanup scheduler

#### Scenario: stop() before start() is safe

- **WHEN** `SourcesMcpServer.stop()` is called before `start()` or after multiple `stop()` calls
- **THEN** no exception is thrown — stop is idempotent

### Requirement: Server version is configurable via BuildConfig

The `serverInfo` in the MCP protocol `initialize` response SHALL report the version defined in `BuildConfig.APP_VERSION` rather than a hardcoded constant.

#### Scenario: Version matches BuildConfig

- **WHEN** an MCP client completes protocol initialization
- **THEN** the `serverInfo.version` field in the `initialize` result equals the `BuildConfig.APP_VERSION` value

### Requirement: Server startup failures are logged

If the MCP server fails to start the transport or create the session, the process SHALL log the error before exiting rather than leaving an uncaught exception. The non-zero exit code is accepted as residual risk (cannot be asserted in-process).

#### Scenario: Transport failure is logged

- **WHEN** `SourcesMcpServer.start()` encounters a transport or session creation failure
- **THEN** the error is logged and the process exits

### Requirement: Atomic server initialization and thread-safe access

The `server` field in `SourcesMcpServer` SHALL be initialized atomically under a `Mutex` that covers the ENTIRE `connect()` operation — server construction AND `createSession(transport)`. Concurrent `connect()` calls SHALL NOT construct multiple `Server` instances. The `stop()` method SHALL safely handle a null (never-initialized) server and SHALL be idempotent when called multiple times after initialization.

A `@Volatile stopped` lifecycle flag SHALL gate initialization: `stop()` SHALL set it before acquiring the initialization `Mutex`, and `connect()` SHALL check it under the lock, so that a `connect()` that follows or races with `stop()` SHALL fail fast with `IllegalStateException` rather than constructing or publishing a live server after shutdown has been requested. Because the Mutex covers session creation, `stop()` can never close the server between construction and `createSession()` — there is no TOCTOU window.

#### Scenario: Concurrent connect() initializes server exactly once

- **WHEN** two coroutines call `connect()` concurrently on the same `SourcesMcpServer` instance
- **THEN** both receive a valid `ServerSession` and only one `Server` instance is constructed

#### Scenario: stop() before any connect() is safe

- **WHEN** `stop()` is called before any `connect()` call (server is null)
- **THEN** `stop()` sets `stopped = true`, acquires the Mutex, observes null server, returns without throwing, and stops the cleanup scheduler

#### Scenario: Repeated stop() after active connection

- **WHEN** `stop()` is called multiple times after a successful `connect()`
- **THEN** no exception is thrown — stop is idempotent regardless of prior connection state

#### Scenario: connect() after stop() fails fast

- **WHEN** `stop()` has been called and a coroutine subsequently calls `connect()`
- **THEN** `connect()` throws `IllegalStateException` ("Server has been stopped") and no new `Server` instance is constructed or published

#### Scenario: stop() during in-flight connect() serializes and closes

- **WHEN** `stop()` is invoked while `connect()` holds the initialization `Mutex` (during construction or `createSession()`)
- **THEN** `stop()` blocks on the same `Mutex` until `connect()` completes (construction + session creation), then closes the published server and stops the cleanup scheduler, so no live server or running cleanup survives the shutdown request

