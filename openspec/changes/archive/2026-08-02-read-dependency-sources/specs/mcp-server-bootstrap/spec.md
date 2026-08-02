## MODIFIED Requirements

### Requirement: Server registers and serves tools over stdio

The MCP server SHALL register `sync_dependencies`, `check_dependencies`, and `read_dependency_sources` as MCP tools and serve them over the configured stdio transport, making them discoverable and callable through the MCP protocol.

#### Scenario: Tools are listed via protocol

- **WHEN** an MCP client connects and calls `listTools()`
- **THEN** the response includes `sync_dependencies`, `check_dependencies`, and `read_dependency_sources` tool definitions, with `read_dependency_sources` serializing `readOnlyHint=false`, `destructiveHint=true`, `idempotentHint=false`, and `openWorldHint=true`

#### Scenario: check_dependencies is callable via protocol

- **WHEN** an MCP client calls `callTool("check_dependencies", {"projectRoot": "<valid-path>"})`
- **THEN** the response is a non-error `CallToolResult` with Markdown content containing `viewExists`, `fresh`, and `currentDepHash` fields

#### Scenario: sync_dependencies is callable via protocol

- **WHEN** an MCP client calls `callTool("sync_dependencies", {"projectRoot": "<valid-path>", "scopes": ["main"]})`
- **THEN** the response is a non-error `CallToolResult` with Markdown content containing the session ID, dependency count, and view path

#### Scenario: read_dependency_sources is callable via protocol

- **WHEN** an MCP client calls `callTool("read_dependency_sources", {"projectRoot": "<valid-path>"})`
- **THEN** the response is a non-error `CallToolResult` with Markdown content containing `viewPath`, `sourcesRoot`, `sessionId`, `createdAt`, `depHash`, `dependencyCount`, `scopes`, and guidance that search/index is unavailable

#### Scenario: Missing projectRoot returns error

- **WHEN** an MCP client calls `callTool("check_dependencies", {})` without a `projectRoot`
- **THEN** the response is an error `CallToolResult` with `isError=true`

#### Scenario: check_dependencies with scopes filters by scope

- **WHEN** an MCP client calls `callTool("check_dependencies", {"projectRoot": "<valid-path>", "scopes": ["compile"]})`
- **THEN** the response is a non-error `CallToolResult` with staleness information filtered to dependencies matching the `compile` scope
