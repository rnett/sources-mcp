## 1. Research Prerequisite

- [x] 1.1 Confirm `io.modelcontextprotocol:kotlin-sdk-testing:0.13.0` provides `ChannelTransport.createLinkedPair()` with the same `Transport` interface as SDK v0.13.0 — verified signature: `createLinkedPair(capacity: Int = 256, dispatcher: CoroutineDispatcher = Dispatchers.Default): ChannelTransport.LinkedTransports`
- [x] 1.2 Confirm `ChannelTransport.LinkedTransports.clientTransport` and `.serverTransport` types satisfy `io.modelcontextprotocol.kotlin.sdk.shared.Transport` (the same interface `StdioServerTransport` implements) — `LinkedTransports` exposes destructurable client/server `ChannelTransport` values in that order
- [x] 1.3 Confirm `server.close()` cross-thread safety in the SDK version — `suspend fun Server.close()` sequentially closes active sessions; `ServerSession.onClose` observes closure
- [x] 1.4 Verify no test logging writes to stdout (confirm `SOURCES_MCP_LOG_DIR` routing) — `logback.xml` configures only `RollingFileAppender`; Gradle test tasks set `SOURCES_MCP_LOG_DIR`

## 2. SourcesMcpServer Refactoring (connect seam + hardening)

- [x] 2.1 Replace `lateinit var server: Server` with `@Volatile private var server: Server? = null`, `private val initMutex = Mutex()`, and `@Volatile private var stopped = false`. Extract construction into `protected open suspend fun buildServer(): Server` (template method; see design D6). Make `stop()` a `suspend fun`: set `stopped = true` FIRST, then `initMutex.withLock { server?.let { s -> try { s.close() } catch (e: Exception) { if (e is CancellationException) throw e; logger.warn(...) } } }`, then `cleanupService.stop()`. `stop()` MUST acquire the same `initMutex` so it cannot observe a partially-initialized state while `connect()` is in flight. Update `main()` shutdown hook to call suspend `stop()` via `runBlocking` (superseded by `registerShutdownHook()` extraction in 3.13).
- [x] 2.2 Add `suspend fun connect(transport: Transport): ServerSession` — under `initMutex.withLock`: `check(!stopped) { "Server has been stopped" }`, `val s = server ?: buildServer().also { newS -> syncCheckTools.registerAll(newS); cleanupService.start(); server = newS }`, `s.createSession(transport)`. Returns the session without joining any completion signal. The Mutex covers the ENTIRE operation (construction AND session creation) — no separate `ensureServer()` method.
- [x] 2.3 Refactor `start()` to use `connect()` — create `StdioServerTransport`, call `connect(transport)`, then `runBlocking { done.join() }` on `session.onClose`
- [x] 2.4 H2: Wrap `start()` transport/session setup in `try-catch` — log startup failure and call `exitProcess(1)` deterministically instead of letting uncaught exception escape
- [x] 2.5 H3: Move `ViewCleanupService.start()` initial `cleanup()` into its launched coroutine — ensure cleanup runs async and does not block server readiness
- [x] 2.6 H4: Replace hardcoded `"0.1.0"` in server-info with `BuildConfig.APP_VERSION` — one-line constant substitution in `Implementation(name, version)`
- [x] 2.7 Add `io.modelcontextprotocol:kotlin-sdk-testing` as `testImplementation` dependency in `build.gradle.kts`, version aligned to the `mcpSdk` ref (0.13.0)
- [x] 2.8 Set `SOURCES_MCP_WORKING_DIR` on the `integrationTest` task in `build.gradle.kts` to `layout.buildDirectory.dir("test-workdir")` (following the existing `SOURCES_MCP_LOG_DIR` pattern). This is the authoritative process-level value; tests do NOT mutate the env var.
- [x] 2.9 Verify compilation via `./gradlew compileKotlin compileIntegrationTestKotlin`

## 3. Protocol Integration Test + McpServerFixture Helper

- [x] 3.1 Create `SourcesMcpServerProtocolIntegrationTest` in `src/integrationTest/kotlin/` — build test skeleton with `runTest(timeout = 2.minutes)` support
- [x] 3.2 Add `io.modelcontextprotocol.kotlin.sdk.client.Client` dependency resolution (part of the main `kotlin-sdk` artifact, already on classpath)
- [x] 3.3 Implement `McpServerFixture` helper (test-only, mirroring gradle-mcp pattern): create `ChannelTransport.createLinkedPair()`, connect `SourcesMcpServer.connect(transports.serverTransport)`, connect `Client(transports.clientTransport)`
- [x] 3.4 In `@BeforeEach`, create a unique fixture subdirectory (`${testMethodName}-${UUID}`) under the shared `SOURCES_MCP_WORKING_DIR` and build a single-dependency NPM/Gradle fixture inside it (reuse `createNpmProject`/`createGradleProject`). In `@AfterEach`, delete the subdirectory recursively. Add a class-level KDoc comment documenting the per-test isolation contract: "The process-level env var is read once per JVM fork. Per-test isolation is achieved via unique fixture subdirectories, not env var mutation."
- [x] 3.5 Test `listTools()` returns both `sync_dependencies` and `check_dependencies` tool definitions
- [x] 3.6 Test `callTool("check_dependencies", {projectRoot})` returns non-error Markdown with `viewExists`/`fresh`/`currentDepHash`
- [x] 3.7 Test `callTool("sync_dependencies", {projectRoot, scopes})` returns non-error Markdown with `sessionId`/`dependencyCount`/`viewPath` and the view directory exists
- [x] 3.8 Test missing `projectRoot` returns error `CallToolResult` with `isError=true`
- [x] 3.9 Test `stop()` before `connect()` does not throw (idempotent stop via null-safe guard)
- [x] 3.10 Test `initialize` result `serverInfo.version` equals `BuildConfig.APP_VERSION` (via MCP protocol initialize)
- [x] 3.11 Verify all protocol tests pass via `./gradlew integrationTest --tests "*SourcesMcpServerProtocolIntegrationTest*"`
- [x] 3.12 Test repeated `stop()` after active connection: `connect()` → verify session active → `stop()` → `stop()` again → assert no exception thrown (proves idempotent stop on a live-then-closed server)
- [x] 3.13 Test shutdown hook wiring (mandatory — no code-inspection fallback). Extract hook registration from `main()` into `internal fun SourcesMcpServer.registerShutdownHook(): Thread` that creates a named hook thread (`Thread({ runBlocking { stop() } }, "sources-mcp-shutdown-hook")`), registers it via `Runtime.getRuntime().addShutdownHook(hook)`, and returns the thread; `main()` calls it. Test: construct `SourcesMcpServer`; call `registerShutdownHook()` and assert the returned `Thread` is non-null and named `"sources-mcp-shutdown-hook"`; assert registration with `assertTrue(Runtime.getRuntime().removeShutdownHook(hook))` (returns `true` only if registered, and de-registers so test JVM is unaffected); then verify the hook's action with `hook.start(); hook.join()` and assert a subsequent `connect()` throws `IllegalStateException` via the `stopped` flag. No reflection, no `--add-opens`. If registration or hook action fails, the test MUST fail loudly.
- [x] 3.14 Test concurrent `connect()` safety: launch two coroutines that both call `connect()` on the same `SourcesMcpServer` instance → assert both return a valid `ServerSession` and only one `Server` instance was constructed (verify via `listTools()` returning consistent results on both sessions, or via a test-visible construction counter)
- [x] 3.15 Test connect-after-stop fails fast: construct `SourcesMcpServer`, call `stop()`, then call `connect(transport)` → assert it throws `IllegalStateException` with message "Server has been stopped" and no `Server` was published
- [x] 3.16 Test stop()/connect() interleaving deterministically (in `runTest` with `StandardTestDispatcher`): a test subclass overrides `buildServer()` to `constructionLatch.countDown(); deferred.await(); return super.buildServer()` (signals construction started, then holds the Mutex). Launch `connect(transport)` in coroutine A → `constructionLatch.await()` (proves connect holds Mutex, suspended in buildServer) → launch `stop()` in coroutine B → `yield()` (lets stop set `stopped = true` and block on Mutex) → `deferred.complete(Unit)` → join both coroutines. Assert: `connect()` returned a valid session (construction + `createSession()` completed under the lock); `stop()` then closed the server (subsequent `connect()` throws `IllegalStateException`); no live server or running cleanup survives shutdown. No timing dependency — ordering is enforced by latches and the single-threaded test dispatcher.

## 4. Component Verification (ViewCleanupService)

- [x] 4.1 Update `ViewCleanupServiceTest.testStartPerformsInitialCleanup` to assert async/eventual cleanup instead of synchronous (current test expects synchronous deletion, will break with H3)
- [x] 4.2 Add test: `start()` with short `cleanupInterval` creates expired view → poll until pruned without manual `cleanup()` call (proves background interval prune works)
- [x] 4.3 Add test: `start()` → `stop()` → add expired view → wait > interval → assert NOT pruned (proves cancellation stops pruning)
- [x] 4.4 Test atomic initialization: two concurrent `connect()` calls (via `launch`) produce the same `Server` instance (identity check or construction-count assertion) — verifies the Mutex-based double-checked locking invariant
- [x] 4.5 Run component tests: `./gradlew test --tests "*ViewCleanupServiceTest*"`
- [x] 4.6 Deterministic readiness test (integration source set). Production changes (see D6): make `ViewCleanupService` and `fun cleanup()` `open`; constructor-inject `cleanupService: ViewCleanupService` into `SourcesMcpServer` (default `ViewCleanupService(env)`). Test: define `BlockingCleanupService(env) : ViewCleanupService(env)` whose `cleanup()` override calls `startLatch.await()` (CountDownLatch on Dispatchers.IO thread), sets `cleaned.set(true)` (AtomicBoolean), then calls `super.cleanup()`. Construct `SourcesMcpServer(cleanupService = blockingService)`, create `ChannelTransport.createLinkedPair()`, call `server.connect(transports.serverTransport)`, connect a real `Client`, assert `listTools()` succeeds WHILE latch is held — proving start is non-blocking and server serves during blocked scan. Then `startLatch.countDown()`, poll until `cleaned.get()` is true. No timing dependency.

## 5. Final Verification

- [x] 5.1 Run full test suite: `./gradlew test integrationTest`
- [x] 5.2 Verify no regressions in existing tests
- [x] 5.3 Confirm round-3 task 4.22 is superseded and documented for closure
- [x] 5.4 Verify all new tests pass: `./gradlew test integrationTest --tests "*SourcesMcpServerProtocolIntegrationTest*" --tests "*ViewCleanupServiceTest*"`