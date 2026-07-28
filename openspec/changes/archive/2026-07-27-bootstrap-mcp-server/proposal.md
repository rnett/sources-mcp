## Why

The MCP server has a `SyncCheckTools` class that registers `sync_dependencies` and `check_dependencies` tools, and a `SourcesMcpServer` class with `start()` and `stop()` methods. While the bootstrap wiring, cleanup scheduler scheduling, and graceful shutdown are implemented in code, they have never been verified through the MCP protocol — no integration test exercises the tools *through the MCP protocol* (Invariant #13 / Server Bootstrap Rule). Without this bootstrap verification, the `sources-mcp` process cannot be launched as a working MCP server with confidence.

## What Changes

- **Harden server bootstrap**: Thread-safe `server` field (`@Volatile Server?`), deterministic failure exit on startup errors, non-blocking initial cleanup scan in `ViewCleanupService`
- **Express server version via `BuildConfig.APP_VERSION`** instead of hardcoded `"0.1.0"`
- **Add MCP protocol-level integration test**: Verify `SyncCheckTools` tools are registered and callable through the MCP protocol via a `ChannelTransport` linked pair (in-memory, no stream redirection), using a real `SourcesViewService` over a tiny fixture
- **Add `connect(transport)` seam**: `SourcesMcpServer` gains `suspend fun connect(transport: Transport): ServerSession` separating server construction from transport binding, enabling test use of `ChannelTransport.createLinkedPair()`
- **Confirm existing items 1-3 are substantially done**: Code evidence shows server registration, cleanup scheduler, and graceful shutdown are already implemented; this change hardens rather than rebuilds them
- Supersedes round-3 task 4.22 (MCP protocol-level integration test)

## Capabilities

### New Capabilities
- `mcp-server-bootstrap`: Ensures the MCP server properly registers tools, serves them over stdio transport, runs the cleanup scheduler in the background, shuts down gracefully on JVM termination, and has an integration test proving tools are reachable through the MCP protocol

### Modified Capabilities
- (No existing spec requirements are changing — this adds new capabilities)

## Impact

- **Source files**: `SourcesMcpServer.kt` (thread-safe server field, `connect()` seam, startup error handling, version constant), `ViewCleanupService.kt` (async initial scan), new `SourcesMcpServerProtocolIntegrationTest.kt` in `src/integrationTest/`
- **Build**: Add `io.modelcontextprotocol:kotlin-sdk-testing` as `testImplementation` (v0.13.0, tracking the `mcpSdk` ref)
- **Testing**: New protocol-level integration test verifying `listTools()` and `callTool()` through real MCP client-server communication via `ChannelTransport.createLinkedPair()`
- **Roadmap**: Supersedes round-3 task 4.22; unblocks end-to-end verification of the server bootstrap
- **Risk**: Low — all production changes are incremental hardening of already-implemented code; the net-new deliverable is the protocol test