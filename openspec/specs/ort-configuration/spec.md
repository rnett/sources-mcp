# ort-configuration Specification

## Purpose
Owns the pass-through-native ORT configuration pipeline: ranked discovery of global `config.yml` and repository `.ort.yml`, loading via ORT's own `OrtConfiguration.load` and Jackson `yamlMapper`, single `AnalyzerConfiguration.merge`, effective-config caching, `show_active_config` observability, and the file-loading security guards.
## Requirements
### Requirement: Ranked ORT Configuration Discovery (New)

The system SHALL discover the global ORT config and the repository ORT config on every sync by default, resolving the ORT data dir as `explicitDir ?: System.getenv("ORT_CONFIG_DIR")?.let(::File) ?: ConfigUtils.getOrtDataDir()` (≈ `~/.ort` / XDG / `%APPDATA%`). The global probe order SHALL be `GLOBAL_PROBE_ORDER = ["config.yml", "config.yaml"]` under the ORT data dir; the repository probe order SHALL be `REPO_PROBE_ORDER = [".ort.yml", ".ort.yaml", ".ort/config.yml", ".ort/config.yaml"]` under the project root. The first existing candidate SHALL win; when multiple candidates exist, the ranked-first SHALL win AND exactly one `REPO_ALT_COLLISION` / `GLOBAL_YML_COLLISION` warning SHALL be recorded per sync (in provenance `warnings` and the server log). Parent-directory walking SHALL NOT be performed in v1 (documented limitation). Discovery and both loads SHALL complete once per sync BEFORE any `findManagedFiles` call (single-scan, Invariant #29).

#### Scenario: Zero-config auto-discovery
- **WHEN** a sync runs with no explicit `ortConfigFile`/`ortRepoConfigFile` and no ORT config on disk
- **THEN** the system SHALL proceed with ORT defaults (empty effective analyzer config) without failing the sync.

#### Scenario: Repo config ranked-first wins
- **WHEN** both `.ort.yml` and `.ort.yaml` exist under the project root
- **THEN** `.ort.yml` SHALL be used (ranked first) and exactly one `REPO_ALT_COLLISION` warning SHALL be recorded per sync.

#### Scenario: ORT_CONFIG_DIR selects the data dir
- **WHEN** `ORT_CONFIG_DIR` is set in the environment (Invariant #28)
- **THEN** global config discovery SHALL probe `ORT_CONFIG_DIR/config.yml` and `ORT_CONFIG_DIR/config.yaml`; when unset, `ConfigUtils.getOrtDataDir()` SHALL be used.

#### Scenario: No parent-directory walk
- **WHEN** a repository config file exists only in a parent directory of the project root
- **THEN** it SHALL NOT be discovered (no upward walk in v1) and the sync SHALL proceed with the repo config absent.

### Requirement: Global Config Loading via OrtConfiguration.load (New)

The system SHALL load the discovered global config with `OrtConfiguration.load(args = ortEnv, file = globalFile)` where `ortEnv = System.getenv().filterKeys { it.startsWith("ort.") }`, delegating environment-over-file precedence and `${VAR}` interpolation to Hoplite inside ORT (NOT re-implemented). Before loading, the candidate file SHALL pass a validation predicate rejecting: UNC paths (`\\` or `//`), lengths above 4096, `..` escaping the base directory, non-absolute paths when explicitly requested, `\u0000` characters, non-regular files, files larger than `MAX_ORT_FILE_BYTES` (1 MiB), and SHALL check `isFile` before `readBytes` (Windows directory guard). On load failure the system SHALL log a WARN, fall back to defaults/empty, and SHALL NOT fail the sync; `CancellationException` SHALL be re-thrown first (Invariant #25).

#### Scenario: Load failure degrades to defaults
- **WHEN** the discovered global config file is malformed or fails validation
- **THEN** the sync SHALL proceed with the global config treated as empty/default and a server-side WARN SHALL be logged.

#### Scenario: Oversized global config is rejected
- **WHEN** the discovered global config file exceeds 1 MiB
- **THEN** the file SHALL be rejected by the validation predicate and the sync SHALL fall back to defaults.

### Requirement: Repository Config Loading via Jackson (New)

The system SHALL load the discovered repository config with Jackson `yamlMapper.readValue<RepositoryConfiguration>(file)` (NOT Hoplite), reading `RepositoryConfiguration.analyzer: RepositoryAnalyzerConfiguration?` as the repo analyzer layer. The same validation predicate as global loading SHALL apply (UNC / length / `..` escape / absolute / `\u0000` / regular file / `MAX_ORT_FILE_BYTES` / `isFile`-before-`readBytes`). On failure the system SHALL log a WARN and use an empty `RepositoryConfiguration`; `CancellationException` SHALL be re-thrown first. Deserialized path-like strings SHALL be validated via `validateDeserializedPath` before any `Path.of`/filesystem use (Invariant #17).

#### Scenario: Malformed repo config degrades to empty
- **WHEN** the discovered repository config file cannot be deserialized
- **THEN** the sync SHALL proceed with an empty `RepositoryConfiguration` and a server-side WARN SHALL be logged.

#### Scenario: Deserialized paths are guarded
- **WHEN** deserialized repository config data is used to build filesystem paths
- **THEN** every `Path.of` SHALL be guarded by `validateDeserializedPath` (UNC/length/`..` traversal/absolute/local/regular-file checks).

### Requirement: Single Merge of Analyzer Configurations (New)

The system SHALL derive the effective analyzer configuration with exactly one merge call, `val merged: AnalyzerConfiguration = ortConfig.analyzer.merge(repoConfig.analyzer)`, relying on ORT's internal scalar-replace + per-package-manager deep merge; excludes/includes resolution and `config.excludes(repoConfig)`-style lazy application SHALL remain inside ORT and SHALL NOT be re-implemented. The effective repository configuration SHALL be the loaded `RepositoryConfiguration` itself (no manual `RepositoryConfiguration(excludes, includes)` synthesis).

#### Scenario: Effective config is the single merge result
- **WHEN** a sync computes its ORT configuration
- **THEN** the `Analyzer` SHALL be constructed with exactly the merged result of `ortConfig.analyzer.merge(repoConfig.analyzer)` and no other analyzer-config derivation SHALL occur.

### Requirement: Effective Configuration Caching (New)

The system SHALL cache the effective ORT configuration keyed by `OrtConfigCacheKey(projectRoot, ortConfigDir, scopes(sorted case-sensitive trimmed deduped), sessionId(UUID per sync, null for read-only checks), globalMtime(Files.getLastModifiedTime winner or null), repoMtime, envSnapshotHash(SHA-256 of sorted normalized `ort.*` env), optionsHash(SHA-256 canonical JSON of tool params including explicit paths))`, with a bounded cache (`Caffeine maximumSize 64` / `expireAfterWrite 5m`, or `BoundedLruCache` equivalent, Invariant #30). `fresh=true` SHALL bypass and evict the cache entry. Scope/session parameters SHALL be part of the key so scoped views do not collide (Invariant #16), and keyed sync mutexes SHALL be removed in `finally` via `withLock` + remove (Invariant #22), sharing the paired `evictBothCaches`/`evictView` atomic eviction (Invariant #23).

#### Scenario: Cache miss on environment change
- **WHEN** the normalized `ort.*` environment snapshot changes between syncs
- **THEN** the effective configuration SHALL be re-derived (cache miss) and the previous entry SHALL be replaced.

#### Scenario: fresh bypasses and evicts
- **WHEN** a sync runs with `fresh=true`
- **THEN** the cached effective configuration SHALL be evicted and re-derived regardless of TTL.

#### Scenario: Cache is bounded
- **WHEN** more than the cache bound distinct effective configurations are requested
- **THEN** the cache SHALL evict entries to stay within `maximumSize 64` / the LRU bound.

### Requirement: Active Configuration Observability (New)

The system SHALL register a `show_active_config` MCP tool accepting `{projectRoot: string}` and returning: `globalFile`, `globalMtime`, `globalSource`, `repoFile`, `repoMtime`, `repoSource`, `envSnapshotHash` (8-char SHA-256 of the sorted `ort.*` env), `warnings` (`[{code, message}]`, deduped by code per sync), `effectiveAnalyzerSummary` (`{allowDynamicVersions, enabledPMs, hasPMConfigs}`), and `cacheKey`. Token/password/secret/key values SHALL be redacted in the client view (Invariant #24). The sync tools' descriptions SHALL state the auto-discovery paths and instruct callers to "use show_active_config to verify".

#### Scenario: Show active config returns provenance
- **WHEN** `show_active_config` is called with a valid `projectRoot`
- **THEN** the result SHALL include the resolved global/repo file paths, mtimes, sources, env snapshot hash, deduped warnings, effective analyzer summary, and the cache key.

#### Scenario: Secrets are redacted
- **WHEN** the effective configuration contains token/password/secret/key values
- **THEN** those values SHALL be redacted in the client-visible output.

### Requirement: Configuration Warning Contract (New)

The system SHALL emit typed, code-bearing configuration warnings deduplicated by code per sync, including at least: `REPO_ALT_COLLISION`, `GLOBAL_YML_COLLISION`, `PIP_INSECURE_ENABLED`, `UNKNOWN_PM`, `ENV_ALIAS_DEPRECATED`, and `FRESH_ALIAS_CONFLICT`. Warnings SHALL be recorded in provenance `warnings` and surfaced inline in the sync result; each code SHALL appear at most once per sync.

#### Scenario: Warning codes are deduplicated
- **WHEN** a single sync would emit multiple warnings with the same code
- **THEN** only one warning with that code SHALL be recorded per sync.

#### Scenario: Warnings surface inline in sync results
- **WHEN** a sync completes with recorded configuration warnings
- **THEN** the sync result SHALL include the warnings inline (path-free, Invariant #24).

### Requirement: Configuration Security Guards (New)

The config package SHALL apply the shared hardening guards: `validateDeserializedPath` on every `Path.of` derived from manifest/SessionView/discovery/override inputs (UNC, length, `..` traversal, absolute-local-only, regular-file checks, `\u0000`); `MAX_ORT_FILE_BYTES = 1 MiB` on all loaded config files; error messages sanitized to `pkg.id.toCoordinates()` / relative paths (never absolute, Invariant #24); `CancellationException` re-thrown in every `catch` (Invariant #25); blocking I/O under `withContext(Dispatchers.IO)` with timed `waitFor(timeout, unit)` + `destroyForcibly()` for any subprocess (Invariants #18/#21); `createDirectories()` inside the try-cleanup scope (Invariant #15); and NO `runBlocking` in the config package (Invariant #19).

#### Scenario: UNC config path is rejected
- **WHEN** a discovery or override path is a UNC path
- **THEN** it SHALL be rejected by `validateDeserializedPath` before any filesystem access.

#### Scenario: Cancellation propagates during load
- **WHEN** a configuration load is cancelled
- **THEN** `CancellationException` SHALL propagate without being swallowed by fallback handling.

