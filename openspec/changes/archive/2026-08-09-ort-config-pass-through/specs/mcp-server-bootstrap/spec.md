# MCP Server Bootstrap Spec

## MODIFIED Requirements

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
