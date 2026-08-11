# Design: ORT configuration pass-through — native file loading, no manual field mapping

## Context

ORT 92.0.0 (`gradle/libs.versions.toml:32`) owns configuration loading and merging end-to-end. The analyzer entry point is `Analyzer(private val config: AnalyzerConfiguration)` — there is NO `File` overload: the caller MUST load files itself. `findManagedFiles(absoluteProjectPath: File, packageManagers, repositoryConfiguration: RepositoryConfiguration): ManagedFileInfo` and `analyze(info: ManagedFileInfo)` are the only scan/analysis entry points. The global `config.yml` is loaded by `OrtConfiguration.load(args: Map<String,String>?, file: File?): OrtConfiguration` via Hoplite `ConfigLoaderBuilder.default().addEnvironmentSource().addPropertySources(...)` with env overlay and `${VAR}` interpolation; the repo `.ort.yml` is Jackson `yamlMapper.readValue<RepositoryConfiguration>(File)` (NOT Hoplite); internal merging is `AnalyzerConfiguration.merge(RepositoryAnalyzerConfiguration)` plus lazy `config.excludes(repoConfig)`-style application inside ORT.

The current hybrid plumbing (`DependencyAnalyzer.kt:91-113`) ignores all of this: it builds an empty `AnalyzerConfiguration()`, loops `withPackageManagerOption`, synthesizes `RepositoryConfiguration(excludes, includes)`, and exposes inner JSON schemas for excludes/includes/packageManagerOptions on the tool `inputSchema` (`SyncCheckTools.kt`). Every ORT field we do not model is simply unavailable. The design principle is: *if we have to manage them and convert them to params ourselves, that's not useful*. This change replaces the whole mapping layer with four pieces of custom code: ranked discovery, two load calls + one merge, a cache-key extension, and observability.

## Goals / Non-Goals

**Goals:**
- Pass ORT's own loaded objects (global `OrtConfiguration`, repo `RepositoryConfiguration`) straight to `Analyzer`, with exactly one merge (`ortConfig.analyzer.merge(repoConfig.analyzer)`).
- Zero-config auto-discovery of `config.yml`/`config.yaml` (global) and `.ort.yml`/`.ort.yaml`/`.ort/config.*` (repo) on every sync, so AI-agent users get full ORT behavior without emitting 30-field YAML through JSON tool params.
- Single-scan invariant (#29): discovery + both loads happen once per sync, before `findManagedFiles`; `findManagedFiles` runs exactly once.
- Keep the existing MCP tool signatures (`projectRoot`/`scopes`/`fresh`/`redownload`); add only the `show_active_config` explainability tool and optional sparse path overrides.
- Delete all manual field mapping (see "What is REMOVED" below) and never re-implement Hoplite env/interpolation or ORT's internal merges.

**Non-Goals:**
- No upward parent-directory walk for repo config in v1 (documented limitation; project-root-only probing).
- No excludes/includes JSON patch on the tool surface until file-write friction is proven (the tool surface ships WITHOUT field mirrors; agents edit `.ort.yml`/`config.yml` on disk).
- No field mirror for `allowDynamicVersions`/`enabled`/`disabled`/`skipExcluded` or PIP aliases.
- No ORT modification; no ORT version change (92.0.0 stays).
- No new configuration schema of our own — the ORT YAML schema IS the schema.

## Decisions

### Pass-through principle (what WE write vs what ORT owns)

| Concern | Owner | Implementation |
|---|---|---|
| Env overlay + `${VAR}` interpolation | ORT | `OrtConfiguration.load(args = ortEnv, file = globalFile)` — Hoplite inside ORT; we only pass `ortEnv = System.getenv().filterKeys { it.startsWith("ort.") }` |
| Repo config deserialization | ORT (Jackson) | `yamlMapper.readValue<RepositoryConfiguration>(file)` — NOT Hoplite |
| Global/repo merge | ORT | `val merged: AnalyzerConfiguration = ortConfig.analyzer.merge(repoConfig.analyzer)` — scalar-replace + per-PM deep merge |
| Excludes/includes application | ORT (lazy) | `config.excludes(repoConfig)` etc. inside `Analyzer`/`ManagedFileInfo`; we do NOT re-implement |
| **Discovery (ranked, no walk)** | **Us** | probe orders below; collision WARN |
| **Two load calls + one merge call** | **Us** | 3 lines total |
| **Cache key extension** | **Us** | `OrtConfigCacheKey` (below) |
| **Observability** | **Us** | `show_active_config` tool + WARN codes |

### What manual mapping is REMOVED vs the prior hybrid

- `AnalyzerConfiguration()` empty + `withPackageManagerOption` loop (`DependencyAnalyzer.kt:91-103`) → replaced by `effective.mergedAnalyzerConfiguration`.
- Manual `RepositoryConfiguration(excludes, includes)` synthesis (`DependencyAnalyzer.kt:105-113`) → replaced by the loaded repo config itself.
- External Hoplite re-implementation (env/property-source handling in our own loader) → delegated to `OrtConfiguration.load`.
- Inner JSON schemas for excludes/includes/packageManagerOptions on tool `inputSchema` (`SyncCheckTools.kt`) → deleted; the tool surface has no ORT field mirrors.
- PIP alias branching and `allowDynamicVersions`/`enabled`/`disabled`/`skipExcluded` plumbing → deleted; expressed natively in `.ort.yml`/`config.yml` per-ecosystem.
- Kept only if later proven needed: sparse path overrides (`ortConfigFile`/`ortRepoConfigFile`) — this change ships NO field mirror, only validated absolute-path overrides.

### NOT re-implemented (explicitly)

Hoplite's environment-over-file precedence and `${VAR}` interpolation; ORT's internal `AnalyzerConfiguration.merge` semantics; ORT's lazy excludes/includes application. If ORT's merge changes behavior in a future version, we inherit it — we do not pin a copy of the semantics.

### Discovery (no upward walk in v1)

ORT data dir resolution (single expression):
```kotlin
val ortDataDir: File = explicitDir ?: System.getenv("ORT_CONFIG_DIR")?.let(::File) ?: ConfigUtils.getOrtDataDir()
```
Probe orders (first existing wins; multiple candidates → ranked-first wins + one WARN per sync):
```kotlin
val GLOBAL_PROBE_ORDER = listOf("config.yml", "config.yaml")          // under ortDataDir
val REPO_PROBE_ORDER  = listOf(".ort.yml", ".ort.yaml", ".ort/config.yml", ".ort/config.yaml") // under projectRoot
```
- Auto-discover BOTH on every sync by default — zero-config for AI agents.
- Collisions (`config.yml`+`config.yaml`, `.ort.yml`+`.ort.yaml`) → `GLOBAL_YML_COLLISION` / `REPO_ALT_COLLISION` WARN into `provenance.warnings` + server log, once per sync.
- No parent-directory walk in v1 (documented in the spec scenario).
- Single-scan: discovery + both loads happen exactly once per sync, BEFORE `findManagedFiles`. Never call `findManagedFiles` before loads.

### Loading & merging (exact calls)

Global: `OrtConfiguration.load(args = ortEnv, file = discovered)` with `ortEnv = System.getenv().filterKeys { it.startsWith("ort.") }` (Hoplite does env>file + interpolation internally). Repo: `yamlMapper.readValue<RepositoryConfiguration>(file)`. Merge (single line): `val merged: AnalyzerConfiguration = ortConfig.analyzer.merge(repoConfig.analyzer)`. Excludes/includes merging is lazy inside ORT — do not copy manually.

Validation predicate before any load (shared by both paths; `isFile` guard before `readBytes` is the Windows directory guard):
```kotlin
fun validateConfigFile(file: File, base: File, explicit: Boolean): Boolean =
    !file.path.contains("\\\\") && !file.path.contains("//") &&          // reject UNC
    file.path.length <= 4096 &&
    !file.path.split(File.separator).any { it == ".." } &&                // no .. escaping base
    (!explicit || file.isAbsolute) &&
    !file.path.contains("\u0000") &&
    file.isFile && file.isRegularFile &&
    file.length() <= MAX_ORT_FILE_BYTES                                    // 1 MiB
```
On failure: WARN + fallback to defaults/empty, never fail sync; re-throw `CancellationException` first (Invariant #25).

Precedence (external view, top wins):
1. explicit path (`ortConfigFile`/`ortRepoConfigFile`) — when a sparse override is present
2. `$projectRoot/.ort.yml` (first probe hit)
3. `$ORT_CONFIG_DIR/config.yml` (Hoplite env>file internally)
4. `ort.*` env
5. defaults
Hoplite already enforces env(4) > file(3); the external overlay is only tool-path > file. Application order = defaults → global file → repo file → tool params (reverse-rank, last non-null wins so tool wins).

### Wiring (single-scan, invariants)

`DependencyAnalyzer.analyzeDependencies` becomes:
```kotlin
val effective = ortConfigLoader.loadEffective(projectRoot)          // discovery + both loads + merge, once
val analyzer = Analyzer(config = effective.mergedAnalyzerConfiguration)
val managedFiles = analyzer.findManagedFiles(
    absoluteProjectPath = projectRoot.toFile(),
    packageManagers = supportedPackageManagers(),
    repositoryConfiguration = effective.repositoryConfiguration
)                                                                    // exactly once
val ortResult = analyzer.analyze(managedFiles).analyzer!!.result.convertToDependencyGraph()
```
- `ManagedFileInfo` value is threaded; no callee may recall `findManagedFiles`.
- Guard: integration spy asserts `findManagedFiles` is called exactly once (single-scan #29).
- `SourcesViewService.sync` threads the effective config; `manifest.json` persists provenance `{globalFile, globalMtimeMs, repoFile, repoMtimeMs, envSnapshotHash, warnings}` with `validateDeserializedPath` + `MAX_MANIFEST_SIZE` guard (Invariant #17).
- `computeDepHash` reuses the same `ManagedFileInfo` (no second scan).

### Tool surface optimized for AI agents

Principle: **Filesystem is source of truth, tools are verbs, `show_active_config` is explainability.** LLMs should not emit 30-field ORT YAML via JSON. This change ships with NO ORT params on sync: `sync_dependencies`/`check_dependencies`/`read_dependency_sources` keep only `projectRoot`/`scopes`/`fresh`/`redownload`. Agents customize by writing/editing `.ort.yml` or `config.yml` on disk and calling sync again; descriptions state the auto-discovery paths and "use show_active_config to verify".

Sparse overrides (included in this all-at-once proposal, marked optional file-path overrides — NOT field mirrors):
```json
{
  "ortConfigFile": { "type": "string", "description": "Optional absolute path to an ORT global config.yml (validated: UNC/length/.. /absolute/regular-file/1MiB). Default: auto-discover." },
  "ortRepoConfigFile": { "type": "string", "description": "Optional absolute path to an ORT repository .ort.yml (same validation). Default: auto-discover." }
}
```
Precedence `explicitFile > discovered > defaults`; validated via `validateDeserializedPath`. No excludes JSON patch until file-write friction is proven.

### Observability: `show_active_config`

Input `{projectRoot: string}`. Output:
```json
{
  "globalFile": "<path or null>", "globalMtime": "<ISO or null>", "globalSource": "<env|file|default>",
  "repoFile": "<path or null>", "repoMtime": "<ISO or null>", "repoSource": "<file|default>",
  "envSnapshotHash": "<8-char SHA-256 of sorted ort.* env>",
  "warnings": [{"code": "REPO_ALT_COLLISION", "message": "..."}],
  "effectiveAnalyzerSummary": {"allowDynamicVersions": false, "enabledPMs": ["Gradle", "NPM"], "hasPMConfigs": true},
  "cacheKey": "<OrtConfigCacheKey repr>"
}
```
WARN codes (deduped by code per sync): `REPO_ALT_COLLISION`, `GLOBAL_YML_COLLISION`, `PIP_INSECURE_ENABLED`, `UNKNOWN_PM`, `ENV_ALIAS_DEPRECATED`, `FRESH_ALIAS_CONFLICT`. Warnings surface inline in the sync result too. Token/password/secret/key values are redacted in the client view (Invariant #24).

### Cache / security / invariants

`OrtConfigCacheKey(projectRoot, ortConfigDir, scopes(sorted case-sensitive trimmed deduped), sessionId(UUID per sync, null for read-only checks), globalMtime(Files.getLastModifiedTime winner or null), repoMtime, envSnapshotHash(SHA-256 of sorted normalized `ort.*` env), optionsHash(SHA-256 canonical JSON of tool params incl explicit paths))`. `Caffeine maximumSize 64 / expireAfterWrite 5m` (or `BoundedLruCache` equivalent, #30). `fresh=true` bypasses + evicts. Scope/session invariants (#16) satisfied by key fields. Concurrency: `flatMapMerge(concurrency = parallelism)` where `parallelism = SOURCES_VIEW_PARALLELISM ?: availableProcessors` (not `chunked(N)` alone, #14/#20). Mutex registry `ConcurrentHashMap<Key, Mutex>` removed in `finally` via `withLock` + remove (#22); `viewCache`+`syncMutexes` share `evictBothCaches` atomic eviction (#23).

Security: `validateDeserializedPath` on every `Path.of` from manifest/SessionView/discovery/overrides (UNC/length/`..` traversal/absolute/local/regular-file/`\u0000`); `MAX_ORT_FILE_BYTES = 1 MiB`; error sanitization uses `pkg.id.toCoordinates()`/relative paths, never absolute (#24); `CancellationException` re-thrown (#25); `withContext(Dispatchers.IO)` + timed `waitFor`/`destroyForcibly` for any subprocess (#18/#21); `createDirectories()` inside try-scope (#15); no `runBlocking` in the config package (#19).

## Risks / Trade-offs

- **File-write friction for agents** → mitigated by documenting the file-edit workflow in tool descriptions and the `read-dependency-sources` skill; if proven painful, a later excludes JSON patch can be layered on without touching the load/merge core.
- **Global config discovery adds ambient behavior** → auto-discovered `~/.ort/config.yml` may surprise; mitigated by `show_active_config` explainability, provenance in the manifest, and WARN codes.
- **Load failures degrade silently** → WARN + fallback never fails a sync; `show_active_config` makes the degradation visible.
- **Windows path/UNC edge cases** → `validateDeserializedPath` + `isFile`-before-`readBytes` + `MAX_ORT_FILE_BYTES` guards, with dedicated UNC-rejection tests.
- **ORT API drift** → we only touch `OrtConfiguration.load`, `yamlMapper.readValue`, `AnalyzerConfiguration.merge`, and the `Analyzer` constructor — the smallest possible surface; merge-semantics changes are inherited, not copied.
- **Cache staleness** → key includes globalMtime/repoMtime/envSnapshotHash/optionsHash; `fresh=true` evicts; TTL 5m bounds staleness.

## Migration Plan

This is a new implementation (no runtime migration): `DependencyRequestOptions` field-mirror fields (`excludes`/`includes`/`packageManagerOptions`/`analyzeSetupPyInsecurely`) and the `SetupPyResolutionRejected` gate move behind the loaded config in the same change; tool call signatures are preserved, so no client migration is required. Rollback = revert to the hybrid plumbing commit; the tool surface is unchanged.

## Open Questions

None that would change the specs or task breakdown: the sparse-override necessity (`ortConfigFile`/`ortRepoConfigFile`) and a future excludes JSON patch are explicitly deferred behind "file-write friction proven", which is a post-ship product decision, not a spec decision.
