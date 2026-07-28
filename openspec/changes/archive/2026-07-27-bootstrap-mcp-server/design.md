## Context

The view-directory-lifecycle implementation introduced `SyncCheckTools` (registers `sync_dependencies` and `check_dependencies` MCP tools), `SourcesMcpServer` (bootstrap with `start()`/`stop()`), and `ViewCleanupService` (cleanup scheduler). A code investigation during planning revealed that the bootstrap wiring, scheduler wiring, and graceful shutdown are substantially already implemented — the roadmap"s "wiring isn"t complete" description was stale.

**Current state reconciliation:**

| Roadmap item | Code status |
|---|---|
| Wire server bootstrap | `SourcesMcpServer.start()` builds Server, calls `syncCheckTools.registerAll(server)`, opens `StdioServerTransport`, and runs the session loop |
| Wire cleanup scheduler | `ViewCleanupService.start()` runs a synchronous `cleanup()` then a `delay`-based interval loop; it is called from `start()` |
| Graceful shutdown | `stop()` calls `server.close()` + `cleanupService.stop()`; `main()` registers a shutdown hook |
| MCP protocol integration test | **Missing** — only `SourcesViewServiceIntegrationTest` exists (calls `service.sync()` directly, not through MCP protocol) |

This changes the scope of Phase 1 from "wire what isn"t wired" to "harden what exists and add the missing protocol test."

## Goals / Non-Goals

**Goals:**
- Harden server bootstrap: thread-safe `server` field, clean failure exit, non-blocking startup scan
- Express server version via `BuildConfig.APP_VERSION` instead of hardcoded `"0.1.0"`
- Add MCP protocol-level integration test proving tools are registered and callable through the protocol
- Supersede round-3 task 4.22 (protocol integration test)

**Non-Goals:**
- No HTTP/SSE transport (future phase)
- No extraction of `SourcesViewService` God Object (deferred to Phase 6)
- No cache boundedness or other invariant work (covered in other phases)
- No subprocess smoke test (in-process protocol test is sufficient for Phase 1)
- No production interface seam for testability (use real service + fixture)

## Decisions

1. **Reframe, don"t rebuild (D1)**: Phase 1 = verify + harden existing bootstrap (items 1–3) + add protocol test (item 4). Rationale: code evidence shows items 1–3 are implemented; rebuilding would duplicate Phase 0 and violate scope faithfulness.

2. **Stdio-only transport for Phase 1 (D2)**: Do not add an env-driven transport selector or wire HTTP/SSE. Rationale: roadmap targets stdio; `SourcesMcpEnvironment` has no transport field; YAGNI. HTTP/SSE surfaced as a future capability.

3. **Transport-injectable server + ChannelTransport linked pair for protocol test (D3)**: Separate server construction + tool registration from transport binding, mapped to this project's SDK API (`io.modelcontextprotocol:kotlin-sdk` v0.13.0, which exposes `Server.createSession(transport)`). `SourcesMcpServer` gains `suspend fun connect(transport: Transport): ServerSession` where `Transport` is `io.modelcontextprotocol.kotlin.sdk.shared.Transport` (implemented by both `StdioServerTransport` and `ChannelTransport`). `connect(transport)`:
   - Runs idempotent server initialization AND session creation atomically under `initMutex.withLock` — constructs the `Server` (`serverInfo`, `options`) and `syncCheckTools.registerAll(server)` exactly once, plus `cleanupService.start()`, then calls `server.createSession(transport)` — all inside the same lock (see D5/H1)
   - Returns the connected `ServerSession` **without joining** any completion signal
   
   `start()` remains the stdio entry point and is the **only** path that blocks:
   ```kotlin
   fun start() {
       val transport = StdioServerTransport(System.`in`.asSource().buffered(), System.out.asSink().buffered())
       runBlocking {
           val session = connect(transport)
           val done = Job(); session.onClose { done.complete() }; done.join()
       }
   }
   ```
   
   The protocol test (in `runTest(timeout = 2.minutes)`) creates a linked in-memory pair via `ChannelTransport.createLinkedPair()` from `io.modelcontextprotocol:kotlin-sdk-testing` (v0.13.0, tracking the project's `mcpSdk` ref), calls `server.connect(transports.serverTransport)`, connects a real `Client` to `transports.clientTransport`, then asserts `listTools()` and `callTool()` round-trip through the protocol. No `runBlocking` appears on the test path — the `ChannelTransport` session loop is driven by channels. Rationale: matches the proven gradle-mcp pattern while mapping faithfully to this repo's `createSession` API; hermetic, fast, no process management, no System-stream redirection.

4. **Real service + fixture, process-level env var, per-test subdirectory isolation (D4)**: The protocol test constructs a real `SourcesMcpServer` (thus a real `SourcesViewService`) and wires it to the in-memory transport via `connect(serverTransport)` — no test-only interface or seam beyond the `connect()` seam that production also uses.

   **Test-environment ownership contract (single source of truth):**

   - The `integrationTest` task in `build.gradle.kts` sets `SOURCES_MCP_WORKING_DIR` to a build-relative directory (e.g., `layout.buildDirectory.dir("test-workdir").get().asFile.absolutePath`). This is the **authoritative, process-level** value that `SourcesMcpEnvironment.fromEnv()` reads via `System.getenv()`. It is set once per JVM fork and is **never mutated by tests**.
   - Tests do **not** attempt to change the environment variable per-test (impossible without reflection hacks on `System.getenv()`).
   - Per-test isolation is achieved via **unique fixture subdirectories** within the shared working directory. In `@BeforeEach`, each test creates a subdirectory named `${testMethodName}-${UUID.randomUUID()}` under the working dir and builds its NPM/Gradle fixture inside it (reusing `createNpmProject`/`createGradleProject`). In `@AfterEach`, the subdirectory is deleted recursively.
   - `SourcesMcpEnvironment` resolves `viewsDir`, `casDir`, etc. relative to the working dir, so all tests share the same base directories but operate on distinct project fixtures. CAS entries are content-addressed and immutable, so sharing is safe.

   **Documentation note** (to be included as a comment in the test class and in tasks.md): "The process-level env var is read once per JVM fork. Per-test isolation is achieved via unique fixture subdirectories, not env var mutation."

   A small test-only `McpServerFixture` helper (mirroring gradle-mcp) orchestrates the handshake: create linked pair → `server.connect(transports.serverTransport)` → `client.connect(transports.clientTransport)`. Rationale: truly end-to-end with zero production code change beyond `connect()`; the heavy multi-dependency ORT path is already proven by `SourcesViewServiceIntegrationTest`.
5. **Harden, don"t rewrite (D5)**: Four targeted hardening changes:
   - H1: Atomic server initialization and session creation under a single Mutex with a `stopped` lifecycle flag. Replace `lateinit var server: Server` with `private val initMutex = Mutex()`, `@Volatile private var server: Server? = null`, and `@Volatile private var stopped = false`. `connect(transport)` performs the ENTIRE initialization-and-session-creation sequence under `initMutex.withLock`: `check(!stopped) { "Server has been stopped" }`; `val s = server ?: buildServer().also { newS -> syncCheckTools.registerAll(newS); cleanupService.start(); server = newS }`; `s.createSession(transport)`. There is no separate `ensureServer()` method — its logic is inlined into `connect()` so the Mutex covers construction AND session creation, eliminating the TOCTOU window where `stop()` could close the server between construction and `createSession()`. Server construction is extracted into `protected open suspend fun buildServer(): Server` (a template method for the interleaving test). `stop()` becomes a `suspend fun`: it sets `stopped = true` (volatile write) FIRST, then acquires the SAME `initMutex` to close any published server — `initMutex.withLock { server?.let { s -> try { s.close() } catch (e: Exception) { if (e is CancellationException) throw e; logger.warn("Error closing server", e) } } }` — then calls `cleanupService.stop()`. Lifecycle states (exactly one outcome per race): (1) `stop()` before `connect()` → `check(!stopped)` throws `IllegalStateException`, no server constructed; (2) `connect()` completes before `stop()` → session returned, then `stop()` closes server; (3) `stop()` during `connect()` → `stop()` blocks on Mutex until `connect()` finishes (construction + `createSession()`), then closes the published server. Holding the Mutex during `createSession()` (suspend I/O) is safe — `Mutex.withLock` suspends, does not block a thread; this is a single-use initialization lock. The shutdown hook invokes suspend `stop()` via `runBlocking` (plain hook thread — Invariant #19 does not apply). Repeated `stop()` calls remain safe — `Server.close()` on an already-closed instance is a no-op (research task 1.3; if not, add `AtomicBoolean` guard).
   - H2: Deterministic log-and-exit on startup failure — wraps transport/session setup so failures exit non-zero with a clear log
   - H3: Async initial cleanup scan — moves the synchronous `cleanup()` call in `ViewCleanupService.start()` into the launched coroutine so it doesn"t block server readiness
   - H4: Use `BuildConfig.APP_VERSION` instead of hardcoded `"0.1.0"` in server-info
6. **Minimal testability accommodations, not interface seams (D6)**: Three findings require deterministic tests that cannot be written against the current `final`/hardcoded wiring. The accepted production changes are: (a) make `ViewCleanupService` and `fun cleanup()` `open`, and constructor-inject `cleanupService: ViewCleanupService` into `SourcesMcpServer` (defaulting to the current `ViewCleanupService(env)`) — required by the Finding-2 readiness test; (b) the `protected open suspend fun buildServer()` template method in H1 — required by the Finding-1 interleaving test; (c) extract `internal fun registerShutdownHook(): Thread` from `main()` — required by the Finding-3 hook test. These are narrow, idiomatic accommodations (an `open` modifier, a defaulted constructor parameter, a template method, an `internal` extraction). They do NOT introduce a test-only interface abstraction; the non-goal "No production interface seam for testability" is narrowed accordingly to mean "no interface wrapper around `SourcesViewService` / no DI framework."

## Risks / Trade-offs

- **Resolved — transport availability**: The MCP SDK provides `ChannelTransport.createLinkedPair()` (`kotlin-sdk-testing`), so the in-process protocol test uses a channel-based linked pair. No piped-stream or subprocess fallback is needed; the Invariant #18 subprocess-timeout concern is retired.
- **Risk**: `server.close()` from shutdown hook thread while session loop runs on main `runBlocking` may not be thread-safe in this SDK version. → **Mitigation**: Phase A research confirms SDK cross-thread behavior; the `@Volatile Server?` hardening mitigates the `lateinit` race.
- **Risk**: The protocol test is heavier than a mocked alternative (real ORT analyzer). → **Mitigation**: Use minimal single-dependency fixture; ORT path is bounded and already proven by `SourcesViewServiceIntegrationTest`.
- **Risk**: Superseding round-3 task 4.22 without closing it creates orphan tracking. → **Mitigation**: Document in tasks that round-3 4.22 is superseded; handle during round-3 archive.
- **Risk (R5) — Startup-failure exit code (accepted residual risk)**: H2 logs and exits on startup failure, but the guarantee that a failed startup surfaces a non-zero process exit code is accepted as residual risk — no dedicated hook or automated exit-code assertion is added. Rationale: stdio servers are launched by MCP clients that observe process termination directly; an exit-code hook is low value for Phase 1.