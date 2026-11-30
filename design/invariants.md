# Invariants

These are implementation rules the code can't make obvious, each with its reason. Read this before changing code. The numbered rules keep the numbers they had in AGENTS.md (#13–#32), because code comments and past decisions cite them.

## Wiring and specs

- **#13 Every tool is reachable.** A new MCP tool class comes with the server bootstrap that registers it, or with an integration test that calls it through the MCP protocol. A tool nobody registers looks finished and isn't.
- **#26 Constructor changes update every call site.** A change to a service constructor updates unit and integration test call sites in the same change, and `compileIntegrationTestKotlin` must pass. Integration tests aren't compiled by `test`, so breakage hides otherwise. Constructor seams are given defaults.
- **#27 Design pages follow signatures.** When implementation changes a documented contract (parameters, enums, names), the `design/` page that states it changes in the same change.
- **#28 Configurable means read in code.** A value described as configurable by environment variable is read by code. Otherwise the docs name the real mechanism. The variables read today are `SOURCES_MCP_WORKING_DIR`, `SOURCES_VIEW_PARALLELISM`, `SOURCES_VIEW_MAX_AGE_HOURS`, `SOURCES_CAS_GC_ENABLED`, `SOURCES_CAS_GC_MIN_AGE_HOURS`, `SOURCES_MCP_BUILD_ENV_OFFLINE`, `SOURCES_MCP_BUILD_ENV_TIMEOUT_MS`, `SOURCES_MCP_BUILD_ENV_FALLBACK_REGEX`, `ORT_CONFIG_DIR` and `ort.*`.
- **#31 No vendored sources.** No copies of external libraries' source live in the repository outside Gradle-managed dependencies. Prototype leftovers are removed before merge.
- **A missing external toolchain skips the test, never fails it.** A test that needs an ecosystem's CLI (npm, cargo, conan, bower and the like) checks for it and reports itself skipped when it's absent. A machine without one toolchain still gets a meaningful green run, and CI's toolchain check is what guarantees they're all there.
- **#32 Non-exact scope matching is documented.** Any matching beyond exact equality (today, the `:<scope>` suffix match) is stated in the feature's page. Synthetic `build:` scopes match exactly.

## ORT

- **Filter `Unmanaged`** out of `PackageManagerFactory.ALL`, so that real projects are detected reliably.
- **Check `isFile` before reading a managed file.** On Windows, ORT can hand back a directory, and reading it throws Access Denied.
- **Move ORT core and plugin versions together.** Mixed versions fail at runtime with `NoClassDefFoundError`.
- **Flatten after extraction.** Downloads keep a wrapper directory (npm `package/`, GitHub tarballs) until normalization's first step removes it.
- **#29 One managed-files scan per sync.** Within a single sync, file discovery, hashing and analysis share one `findManagedFiles()` call. ORT config is discovered and loaded before it. The hash, the analysis and the view must all describe the same set of files.

## Concurrency and processes

- **#14 Parallelism limits are enforced and tested.** Batch I/O with a user-visible parallelism setting enforces it, with a `Semaphore`, `flatMapMerge`, or `chunked(N)` with per-chunk `awaitAll`. A test asserts the limit by behaviour. An unasserted limit regresses silently.
- **#20 Bounded launches.** When `async` is used per item over a variable-length collection, the number of coroutines launched at once is bounded, not just the number active.
- **#19 No `runBlocking` in shared code.** Code callable from a coroutine is `suspend`, or documents that callers must move it to `Dispatchers.IO`. `runBlocking` inside the pool can deadlock it.
- **#25 Rethrow cancellation.** Any `catch (e: Exception)` in a coroutine rethrows `CancellationException` first. That includes error-code mapping and fail-open paths. Swallowing it breaks structured concurrency and leaves partial state on disk.
- **#18 Subprocesses time out.** Every `waitFor()` is the timed form, with `destroyForcibly()` on timeout. A hung subprocess otherwise holds a pool thread forever.
- **#21 Subprocesses run on `Dispatchers.IO`.** A `ProcessBuilder` call from a coroutine is wrapped in `withContext(Dispatchers.IO)`.
- **#22 Keyed mutexes are removed.** A `ConcurrentHashMap<K, Mutex>` that serializes per-key work has an explicit removal policy. Today that is a reference-counted registry. Otherwise it grows without bound.
- **#23 Paired caches evict together.** Caches that are conceptually one (`viewCache` and `syncMutexes`) are evicted through one API. Eviction is eventual, with a documented exemption for in-flight syncs.
- **#30 Bounded caches.** Every in-memory cache keyed by user input has a maximum size or a TTL. A cache that is deliberately unbounded says so in a comment.
- **#16 Indexes keyed like the cache.** A cross-process index keyed by project root also carries scopes, matching the in-memory cache key.
- **#15 `createDirectories()` inside the try.** In multi-step setup, `createDirectories()` sits inside the `try` whose `finally` or `catch` cleans up. If it sits in an initializer or `.also {}`, a later failure leaks the directory.
- **Temp directories are removed on every exit path**, success, failure and cancellation alike. GC sweeps orphans only eventually, so a leak in a busy sync fills the working directory first.

## CAS and locking

- **Raw before normalized.** The raw entry is committed before the normalized one. The downloader returns only the normalized path.
- **Lock order: barrier, then per-key.** Sync holds the GC barrier across its CAS-active phase, and ORT analysis stays outside it. Reversing the order can deadlock against GC.
- **One `FileChannel` per lock file.** Closing any channel on a file releases every JVM lock held on it.
- **Sanitized keys.** CAS keys are sanitized to `[A-Za-z0-9_-]` by the producer. Manifest keys are relative to the CAS directory. Temp names match two anchored patterns, never a `_tmp_` substring.
- **Dedup never touches the CAS.** KMP dedup changes only what is linked into a view, adds no `findManagedFiles` call, and logs coordinates only.

## Input and output safety

- **#17 Validate what comes off disk.** Data read from `manifest.json` or other on-disk artifacts is validated before it drives filesystem operations.
  - Paths must be absolute and local: UNC paths are rejected in both `\\` and `//` forms, and length is capped at 4096.
  - Manifests are capped at 10 MiB and 50,000 dependencies, and ORT config files at 1 MiB.
  - Use the shared `validateDeserializedPath`. The staleness check parses strictly, and GC parses leniently but aborts on anything unsafe.
- **#24 No paths in client-facing messages.** Exception messages that reach MCP clients name dependencies by coordinates, or use session-relative paths. Full paths go only to server logs. Sanitize where the error is raised, never by scrubbing text.
- **Error codes by type.** Error codes are mapped from exception types, never by parsing message text. The one exception is ORT's `DownloadException` prefix. Every error is exactly two lines (`Error:`, `Hint:`) with a static hint per code.
