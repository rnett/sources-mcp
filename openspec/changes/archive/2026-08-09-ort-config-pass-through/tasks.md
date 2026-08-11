## 1. Ranked ORT Config Discovery (`OrtConfigLoader`)

> Single all-at-once implementation — this change has NO phases. Complete every group below before the change is apply-ready; each task is independently verifiable.

- [ ] 1.1 Add `dev.rnett.sources.mcp.config` package with `OrtConfigLoader` and the constants `GLOBAL_PROBE_ORDER = listOf("config.yml", "config.yaml")` and `REPO_PROBE_ORDER = listOf(".ort.yml", ".ort.yaml", ".ort/config.yml", ".ort/config.yaml")`.
- [ ] 1.2 Implement ORT data-dir resolution as a single expression: `explicitDir ?: System.getenv("ORT_CONFIG_DIR")?.let(::File) ?: ConfigUtils.getOrtDataDir()` (Invariant #28 — the env var is actually read).
- [ ] 1.3 Implement `discoverGlobal(projectRoot, explicitGlobal): File?` and `discoverRepo(projectRoot, explicitRepo): File?`: first existing wins; when multiple candidates exist, ranked-first wins AND record exactly one `GLOBAL_YML_COLLISION` / `REPO_ALT_COLLISION` warning per sync into `provenance.warnings` + server log WARN. No parent-directory walk in v1.
- [ ] 1.4 Unit tests: zero-config → nulls; ranked-first wins; collision records exactly one WARN; `ORT_CONFIG_DIR` selects data dir; parent-dir config is NOT discovered.

## 2. Loading & Validation (global + repo)

- [ ] 2.1 Implement the shared validation predicate `validateConfigFile(file: File, base: File, explicit: Boolean): Boolean` per `design.md`: reject UNC (`\\` or `//`), length > 4096, `..` escaping base, non-absolute when explicit, `\u0000`, non-regular file, `length() > MAX_ORT_FILE_BYTES` (1 MiB); `isFile` check before `readBytes` (Windows directory guard).
- [ ] 2.2 Global load: `OrtConfiguration.load(args = ortEnv, file = discovered)` where `ortEnv = System.getenv().filterKeys { it.startsWith("ort.") }`; on validation/load failure WARN + fall back to `OrtConfiguration()` default, never fail sync; re-throw `CancellationException` first (Invariant #25).
- [ ] 2.3 Repo load: Jackson `yamlMapper.readValue<RepositoryConfiguration>(file)` (NOT Hoplite); on failure WARN + fall back to `RepositoryConfiguration()` empty; re-throw `CancellationException` first. Validate deserialized path-like strings via `validateDeserializedPath` before any `Path.of` use (Invariant #17).
- [ ] 2.4 Unit tests: oversized file rejected; UNC rejected; malformed YAML degrades to defaults; `..` escaping rejected; cancellation propagates during load.

## 3. Merge & Effective Config Model

- [ ] 3.1 Define `EffectiveOrtConfig(mergedAnalyzerConfiguration: AnalyzerConfiguration, repositoryConfiguration: RepositoryConfiguration, globalFile: File?, globalMtimeMs: Long?, repoFile: File?, repoMtimeMs: Long?, envSnapshotHash: String, warnings: List<ConfigWarning>)`.
- [ ] 3.2 Implement `loadEffective(projectRoot, explicitGlobal?, explicitRepo?): EffectiveOrtConfig` — discovery + both loads + the single merge line `val merged: AnalyzerConfiguration = ortConfig.analyzer.merge(repoConfig.analyzer)`; do NOT re-implement ORT's internal excludes/includes/per-PM merge or Hoplite env/interpolation.
- [ ] 3.3 Compute `envSnapshotHash` as an 8-char SHA-256 of the sorted, normalized `ort.*` env snapshot.
- [ ] 3.4 Unit tests: merge line is the only derivation (spy/no other analyzer-config construction); repo analyzer layer (`RepositoryConfiguration.analyzer`) merges into global analyzer config; env snapshot hash is deterministic and stable.

## 4. Effective Configuration Caching

- [ ] 4.1 Define `OrtConfigCacheKey(projectRoot, ortConfigDir, scopes(sorted case-sensitive trimmed deduped), sessionId(UUID per sync, null for read-only checks), globalMtime(Files.getLastModifiedTime winner or null), repoMtime, envSnapshotHash, optionsHash(SHA-256 canonical JSON of tool params incl explicit paths))` (Invariant #16 scope-keyed).
- [ ] 4.2 Implement the bounded effective-config cache (`Caffeine maximumSize 64` / `expireAfterWrite 5m`, or `BoundedLruCache` equivalent, Invariant #30); `fresh=true` bypasses + evicts.
- [ ] 4.3 Concurrency: bound per-key work with `flatMapMerge(concurrency = parallelism)` where `parallelism = SOURCES_VIEW_PARALLELISM ?: availableProcessors` (Invariants #14/#20; not `chunked(N)` alone); keyed `ConcurrentHashMap<Key, Mutex>` removed in `finally` via `withLock` + remove (Invariant #22).
- [ ] 4.4 Unit tests: cache miss on env change; `fresh` bypass+evict; bound enforced; cache-key equality across normalized scope orderings; session-scoped keys do not collide (Invariant #16).

## 5. Wiring (single-scan)

- [ ] 5.1 Rewire `DependencyAnalyzer.analyzeDependencies` (`DependencyAnalyzer.kt:77-141`) to the pass-through flow: `val effective = ortConfigLoader.loadEffective(projectRoot)` BEFORE any `findManagedFiles` call → `Analyzer(config = effective.mergedAnalyzerConfiguration)` → `findManagedFiles(absoluteProjectPath = projectRoot.toFile(), packageManagers = supportedPackageManagers(), repositoryConfiguration = effective.repositoryConfiguration)` exactly once → `analyze(managedFiles)` on the same `ManagedFileInfo`. No callee may recall `findManagedFiles` (single-scan #29).
- [ ] 5.2 Remove the manual mapping from `DependencyAnalyzer.kt:91-113` (empty `AnalyzerConfiguration()` + `withPackageManagerOption` loop, `RepositoryConfiguration(excludes, includes)` synthesis) and the PIP alias/allowDynamicVersions/enabled/disabled/skipExcluded plumbing; delete the now-unused `DependencyRequestOptions` field-mirror fields (`excludes`/`includes`/`packageManagerOptions`/`analyzeSetupPyInsecurely`) and update `DependencyRequestOptions.kt`.
- [ ] 5.3 Move `setup.py` security behind the effective config: keep the path-free `SetupPyResolutionRejected` gate, driven by the effective config instead of a caller flag; emit `PIP_INSECURE_ENABLED` WARN when the effective config enables insecure analysis (`DependencyAnalyzer.kt:97-103,148-164`).
- [ ] 5.4 Thread `EffectiveOrtConfig` through `SourcesViewService.sync` (`SourcesViewService.kt:81-97`) and persist provenance `{globalFile, globalMtimeMs, repoFile, repoMtimeMs, envSnapshotHash, warnings}` into `manifest.json` (`ViewModels.kt` `ViewManifest`) with `validateDeserializedPath` + `MAX_MANIFEST_SIZE` guard (Invariant #17); `computeDepHash` reuses the same `ManagedFileInfo` (no second scan).
- [ ] 5.5 Integration test: spy asserts `findManagedFiles` is invoked exactly once per sync (single-scan #29).

## 6. Tool Surface (filesystem-as-source-of-truth)

- [ ] 6.1 `sync_dependencies`/`check_dependencies`/`read_dependency_sources`: keep only `projectRoot`/`scopes`/`fresh`/`redownload`; DELETE any inner JSON schemas for excludes/includes/packageManagerOptions from tool `inputSchema` (`SyncCheckTools.kt`, `ReadSourcesTools.kt`).
- [ ] 6.2 Add optional sparse overrides `ortConfigFile`/`ortRepoConfigFile` (absolute path strings) to `sync_dependencies` and `read_dependency_sources`, validated via `validateDeserializedPath`, precedence `explicitFile > discovered > defaults`; NOT a field mirror.
- [ ] 6.3 Update tool descriptions to state the auto-discovery paths (`.ort.yml`/`.ort.yaml`/`.ort/config.*` under the project root; `config.yml`/`config.yaml` under the ORT data dir, honoring `ORT_CONFIG_DIR`) and instruct callers to "use show_active_config to verify".
- [ ] 6.4 Update the `read-dependency-sources` skill (`src/main/skills/read-dependency-sources/SKILL.md`) and `docs/tools/two-tool-workflow.md` for the config-file workflow; run `./gradlew :updateToolsList` (AGENTS.md Tool Metadata mandate) and `verifyToolsList`.

## 7. Observability (`show_active_config`)

- [ ] 7.1 Implement the `show_active_config` MCP tool (input `{projectRoot: string}`; `readOnlyHint=true`), returning `{globalFile, globalMtime, globalSource, repoFile, repoMtime, repoSource, envSnapshotHash (8-char), warnings: [{code,message}], effectiveAnalyzerSummary {allowDynamicVersions, enabledPMs, hasPMConfigs}, cacheKey}`; redact token/password/secret/key values in the client view (Invariant #24).
- [ ] 7.2 Define the WARN-code enum/dedup helper (deduped by code per sync): `REPO_ALT_COLLISION`, `GLOBAL_YML_COLLISION`, `PIP_INSECURE_ENABLED`, `UNKNOWN_PM`, `ENV_ALIAS_DEPRECATED`, `FRESH_ALIAS_CONFLICT`; surface warnings inline in the sync result.
- [ ] 7.3 Register `show_active_config` in the server bootstrap per the Server Bootstrap Rule (#13) — `SourcesMcpServer.connect` or an MCP-protocol integration test.
- [ ] 7.4 Integration tests: `show_active_config` returns provenance via protocol; missing `projectRoot` yields `PROJECT_ROOT_BLANK` structured error; secrets redacted; WARN dedup (same code once per sync).

## 8. Hardening & Security

- [ ] 8.1 Apply `validateDeserializedPath` to every `Path.of` from manifest/SessionView/discovery/overrides (UNC/length/`..` traversal/absolute/local/regular-file/`\u0000`); `MAX_ORT_FILE_BYTES = 1 MiB` on all loaded config files.
- [ ] 8.2 Error sanitization: client-visible messages use `pkg.id.toCoordinates()`/relative paths, never absolute (Invariant #24); `CancellationException` re-thrown in every `catch` (Invariant #25); blocking I/O under `withContext(Dispatchers.IO)` with timed `waitFor(timeout, unit)` + `destroyForcibly()` for any subprocess (Invariants #18/#21); `createDirectories()` inside the try-cleanup scope (Invariant #15); no `runBlocking` in the config package (Invariant #19).
- [ ] 8.3 Unit/integration tests: UNC config path rejected; oversized manifest rejected; cancellation propagates during load; absolute-path leaks absent from client-visible errors.

## 9. Spec Delta + Validation

- [ ] 9.1 Finalize `specs/ort-configuration/spec.md` (new capability), `specs/dependency-analysis/spec.md` (MODIFIED requirements), and `specs/mcp-server-bootstrap/spec.md` (MODIFIED tool registration); run `openspec validate ort-config-pass-through --strict` and fix any validation errors.
- [ ] 9.2 Run `./gradlew test integrationTest` (Integration Test Inclusion Rule) and `./gradlew :updateToolsList` after any tool-description changes; confirm the `findManagedFiles == 1` spy, cache-miss-on-env-change, UNC-rejection, and WARN-dedup tests pass.
