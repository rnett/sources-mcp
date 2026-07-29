# normalization-pipeline Specification

## Purpose
TBD - created by archiving change normalization-pipeline. Update Purpose after archive.
## Requirements
### Requirement: Pipeline Execution
The system SHALL run a mandatory normalization pipeline per-dependency. The pipeline is always required — there is no nullable bypass or optional normalization path. The pipeline operates on a copy of the committed raw CAS entry and produces a derived normalized CAS entry. The pipeline SHALL execute composable steps in a fixed order, checking each step's `appliesTo()` condition before invoking `apply()`.

#### Scenario: Pipeline runs after raw CAS commit
- **WHEN** ORT has downloaded and extracted a dependency source and the raw CAS entry has been committed
- **THEN** the system copies the raw CAS entry to a temp work directory and invokes the normalization pipeline on that work directory

#### Scenario: Pipeline skipped on normalized cache hit
- **WHEN** a normalized CAS entry (`norm-v1-<rawCasKey>`) already exists for the given raw entry
- **THEN** the system returns the normalized path directly without executing the pipeline

#### Scenario: Step applicability gating
- **WHEN** the pipeline iterates through configured steps
- **THEN** each step is only applied when `appliesTo(context)` returns true for the current context

### Requirement: CAS Lifecycle — Two-Stage Commit
The system SHALL use a two-stage commit model for CAS entries. The raw CAS entry is committed first as the immutable source of truth. The normalized entry is derived from a copy of the raw entry and committed separately under the key `norm-v1-<rawCasKey>`.

#### Scenario: Raw miss — download and commit raw first
- **WHEN** a dependency's raw sources are not present in CAS
- **THEN** the system downloads via ORT, commits the raw extraction to CAS under its content-hash key, and then proceeds to normalization

#### Scenario: Raw hit — skip download
- **WHEN** a dependency's raw CAS entry already exists
- **THEN** the system skips the download and proceeds directly to normalization from the existing raw entry

#### Scenario: Normalized miss — derive from raw
- **WHEN** the normalized CAS entry does not exist for a given raw entry
- **THEN** the system copies the raw CAS entry to a temp work directory, runs the full pipeline, and atomically commits the result as `norm-v1-<rawCasKey>`

#### Scenario: Normalized hit — return immediately
- **WHEN** the normalized CAS entry already exists
- **THEN** the system returns the normalized path without executing the pipeline

#### Scenario: Commit order is raw before normalized
- **WHEN** both raw and normalized entries need to be created
- **THEN** the raw entry is always committed first; the normalized entry is derived from the committed raw entry

#### Scenario: Downloader returns normalized path
- **WHEN** `DependencySourcesDownloader.downloadSources()` completes
- **THEN** it returns the path to the normalized CAS entry, never the raw entry

#### Scenario: Failed normalization preserves raw entry
- **WHEN** the normalization pipeline throws an exception during processing
- **THEN** the raw CAS entry remains intact and usable; no partial normalized entry is visible to consumers; the next access retries normalization from the raw entry

#### Scenario: View sourcesDir points to normalized entry
- **WHEN** a session view is created for a dependency
- **THEN** the view's `sourcesDir` symlink/junction points to the normalized CAS entry path (`norm-v1-<rawCasKey>`), never to the raw entry

### Requirement: Ecosystem Detection
The system SHALL detect the package ecosystem using a deterministic two-phase scan algorithm with a fixed priority order. The detection algorithm is:

1. Scan the work directory **root** for all known manifest files.
2. Collect the set of ecosystems whose manifests are present.
3. If exactly one ecosystem is detected → use that ecosystem.
4. If multiple ecosystems are detected → select the highest-priority ecosystem using the fixed order: **JVM > NPM > PYTHON > CARGO > GO**.
5. If no manifests are found at root → scan **one level deep** (immediate subdirectories only) and repeat steps 2–4.
6. If still no manifests are found → ecosystem is **UNKNOWN**.

**Complete manifest table:**

| Ecosystem | Manifest files |
|-----------|---------------|
| JVM | `pom.xml`, `build.gradle`, `build.gradle.kts`, `settings.gradle`, `settings.gradle.kts`, `build.groovy`, `mvnw`, `gradlew` |
| NPM | `package.json` |
| PYTHON | `setup.py`, `setup.cfg`, `pyproject.toml`, `requirements.txt` |
| CARGO | `Cargo.toml` |
| GO | `go.mod` |

#### Scenario: Maven POM detected at root
- **WHEN** a `pom.xml` file exists in the work directory root
- **THEN** the ecosystem is classified as JVM

#### Scenario: Multiple ecosystems at root — priority wins
- **WHEN** both a `build.gradle` (JVM) and a `package.json` (NPM) exist at the work directory root
- **THEN** the ecosystem is classified as JVM because JVM has higher priority than NPM

#### Scenario: package.json takes precedence over lower-priority manifests
- **WHEN** both a `package.json` (NPM) and a `requirements.txt` (Python) exist at the same scan depth
- **THEN** the ecosystem is classified as NPM because NPM has higher priority than PYTHON

#### Scenario: No manifest at root — scan one level deep
- **WHEN** no recognized manifest file exists at the work directory root but a `Cargo.toml` exists in an immediate subdirectory
- **THEN** the ecosystem is classified as CARGO

#### Scenario: No manifest found anywhere
- **WHEN** no recognized manifest file exists at root or in any immediate subdirectory
- **THEN** the ecosystem is classified as UNKNOWN

### Requirement: Extraction & Base Flattening
The system SHALL flatten wrapper directories by detecting when the work directory contains exactly one top-level entry that is a directory, and moving all of its contents up one level. This step replaces the existing `flattenSubdirectory()` method.

#### Scenario: Single wrapper directory detected
- **WHEN** the work directory contains exactly one entry and that entry is a directory
- **THEN** the system moves all contents from that subdirectory to the work directory root

#### Scenario: Multiple entries — no flattening
- **WHEN** the work directory contains two or more top-level entries
- **THEN** the extraction flattening step does nothing

### Requirement: Monorepo Isolation
When the provenance is VCS and a `vcsSubdirectory` path is specified, the system SHALL isolate that subdirectory as the effective work root, moving all operations under it. This step applies only to VCS-provenanced dependencies.

#### Scenario: VCS with subdirectory
- **WHEN** provenance is VCS and vcsSubdirectory is set to "packages/core"
- **THEN** the system isolates the "packages/core" subdirectory as the new work root

#### Scenario: Non-VCS provenance
- **WHEN** provenance is ARTIFACT
- **THEN** the monorepo isolation step does nothing

### Requirement: Global Pruning
The system SHALL delete files and directories matching these global noise patterns:
- **Version Control**: `.git/`, `.svn/`, `.hg/`
- **IDE/Editor Configs**: `.idea/`, `.vscode/`, `*.iml`, `*.ipr`
- **CI/CD & Tooling**: `.github/`, `.gitlab-ci.yml`, `.circleci/`, `.husky/`
- **Build Configurations & Wrappers**: `gradle/`, `.mvn/`, `gradlew`, `gradlew.bat`, `mvnw`, `mvnw.cmd`, `.bsp/`, `.kotlin/`
- **Compiled Bytecode/Objects**: `*.class`, `*.jar`, `*.o`, `*.obj`, `*.pyc`, `*.pyo`, `*.pyd`, `*.so`, `*.dll`, `*.dylib`
- **Minified & Obfuscated Code**: `*.min.js`, `*.min.css`
- **Debugging Artifacts**: `*.map` (Sourcemaps)
- **Media & Binaries**: `*.png`, `*.jpg`, `*.jpeg`, `*.gif`, `*.webp`, `*.svg`, `*.ico`, `*.ttf`, `*.woff`, `*.woff2`, `*.eot`, `*.mp3`, `*.mp4`, `*.wav`, `*.avi`
- **Local Environments**: `node_modules/`, `venv/`, `.venv/`, `.env/`, `.tox/`, `__pycache__/`, `vendor/`
- **Test Coverage & Reports**: `coverage/`, `htmlcov/`, `test-results/`, `.pytest_cache/`, `.eslintcache`

#### Scenario: VCS directories removed
- **WHEN** global pruning executes
- **THEN** all `.git/`, `.svn/`, `.hg/` directories are deleted

#### Scenario: Compiled bytecode removed
- **WHEN** global pruning executes
- **THEN** all `*.class`, `*.pyc`, `*.jar`, and `__pycache__/` entries are deleted

#### Scenario: IDE configs removed
- **WHEN** global pruning executes
- **THEN** all `.idea/`, `.vscode/`, `*.iml` files are deleted

### Requirement: VCS Blacklisting
When the provenance is VCS, the system SHALL additionally remove documentation sites, examples, test data, scripts, design assets, and lockfiles that commonly appear in version-controlled source distributions but are not part of the library's API surface.

**Blacklist patterns for VCS-only:**
- Documentation/sites: `docs/`, `site/`, `website/`, `gh-pages/`, `doc/`, `man/`
- Examples: `examples/`, `demo/`, `samples/`, `playground/`, `tutorial/`
- Test data: `test-data/`, `__snapshots__/`, `fixtures/`, `mocks/`
- Scripts: `scripts/`, `tools/`, `maintenance/`, `tasks/`
- Design: `design/`, `assets/`, `images/`, `ui/`, `figma/`
- Lockfiles: `package-lock.json`, `yarn.lock`, `pnpm-lock.yaml`, `Cargo.lock`, `Gemfile.lock`, `poetry.lock`

#### Scenario: VCS blacklist removes example code
- **WHEN** the work directory contains an `examples/` folder
- **THEN** the VCS blacklist step deletes the `examples/` directory

#### Scenario: Artifact provenance skips VCS blacklist
- **WHEN** provenance is ARTIFACT
- **THEN** the VCS blacklist step does nothing

### Requirement: Targeted Pruning Per Ecosystem
The system SHALL apply ecosystem-specific pruning rules after global pruning to remove build artifacts and unnecessary directories unique to each ecosystem.

**NPM**: If `src/` or `tsconfig.json` exists at root, delete `dist/`, `lib/`, `build/`, `out/`. Otherwise (only transpiled JS published), KEEP dist/ and lib/ as they are the source.
**Python**: Remove `*.egg-info/`, `*.egg/`, `build/`, `dist/`, `.eggs/`, `*.dist-info/`
**JVM**: Remove `build/`, `out/`, `target/`, `bin/`, `classes/`
**Cargo**: Remove `target/`, `Cargo.lock`
**Go**: Remove `bin/`, `obj/`, `vendor/`

#### Scenario: NPM keeps src, removes dist
- **WHEN** ecosystem is NPM and `src/` exists at root
- **THEN** the system preserves `src/` and removes `dist/` and `node_modules/`

#### Scenario: NPM keeps dist when no TypeScript source
- **WHEN** ecosystem is NPM but no `src/` or `tsconfig.json` exists at root
- **THEN** the system keeps `dist/` and `lib/` as they contain the published source

#### Scenario: Python removes egg-info and dist-info
- **WHEN** ecosystem is PYTHON
- **THEN** the system removes all `*.egg-info/`, `*.dist-info/`, and `build/` directories

#### Scenario: Cargo removes target
- **WHEN** ecosystem is CARGO
- **THEN** the system removes the `target/` directory

### Requirement: Structural Reorganization (JVM Source Root Hoisting)
For JVM ecosystems, the system SHALL hoist recognized language source roots from deep nested paths (`src/main/{java,kotlin,scala,clojure}`) directly to the work directory root, placing their contents where consumers expect top-level packages. The system SHALL preserve all non-hoisted `src/` content and SHALL delete `src/main/` or `src/` only when those directories are empty after hoisting.

#### Scenario: Standard Java layout
- **WHEN** ecosystem is JVM and `src/main/java/` exists with package structure
- **THEN** the contents of `src/main/java/` are moved to the work directory root preserving inner package directories

#### Scenario: Kotlin source root
- **WHEN** ecosystem is JVM and `src/main/kotlin/` exists
- **THEN** the contents of `src/main/kotlin/` are moved to the work directory root preserving inner package directories

#### Scenario: Non-hoisted source content is preserved
- **WHEN** a recognized language root is hoisted and `src/main/resources/` or other non-hoisted content remains
- **THEN** the remaining content stays under `src/`, and only directories made empty by hoisting are deleted

#### Scenario: Missing standard layout — no change
- **WHEN** ecosystem is JVM but no recognized `src/main/` language root exists
- **THEN** the structural reorganization step does nothing

### Requirement: CAS Caching — Normalized Key Derivation
The system SHALL derive the normalized CAS key using the format `norm-v1-<rawCasKey>`, where `v1` is a constant pipeline version string. Artifact raw keys SHALL use the available source or binary artifact hash. VCS raw keys SHALL include the sanitized VCS type, URL, revision, and `vcsProcessed.path`. The normalized entry SHALL be a derived, evictable generation that re-computes from the raw entry on miss.

#### Scenario: Normalized key derivation
- **WHEN** a raw CAS entry with key `abc123` exists
- **THEN** the normalized entry key is `norm-v1-abc123`

#### Scenario: VCS subdirectories do not collide
- **WHEN** two packages use the same VCS repository URL and revision but have different `vcsProcessed.path` values
- **THEN** their raw CAS keys and corresponding normalized CAS keys are different

#### Scenario: Pipeline version bump invalidates cache
- **WHEN** the pipeline version constant changes from `v1` to `v2`
- **THEN** all existing `norm-v1-*` entries are logically invalidated and re-derived as `norm-v2-*`

### Requirement: CAS Caching — Atomic Writes
The system SHALL write normalized entries atomically by first writing to a temporary directory named `_tmp_<UUID>`, then performing an atomic move (`Files.move(..., ATOMIC_MOVE)`) to the final CAS key directory. A lock file per normalized key SHALL prevent concurrent derivation of the same entry.

#### Scenario: Atomic write succeeds
- **WHEN** the pipeline completes on a temp directory
- **THEN** the system atomically moves the temp directory to the final normalized CAS key

#### Scenario: Concurrent derivation blocked
- **WHEN** two concurrent requests need to normalize the same raw entry
- **THEN** the second request waits on the lock file until the first derivation completes

### Requirement: CAS Caching — Force Redownload Behavior
When a force redownload is requested, the system SHALL delete the current normalized CAS entry (`norm-v1-<rawCasKey>`) and the raw CAS entry before downloading and normalizing fresh source bytes. Entries from older pipeline versions are not addressed by the current normalized key and remain untouched.

#### Scenario: Force redownload clears current entries
- **WHEN** a dependency with existing raw and current normalized entries is requested with `forceRedownload=true`
- **THEN** the current normalized entry and raw entry are deleted before the dependency is downloaded again

#### Scenario: Deletion failure aborts refresh
- **WHEN** deletion of a stale raw or normalized entry fails
- **THEN** the force-redownload operation propagates the failure rather than continuing with potentially stale state

#### Scenario: Normalized entry is re-derived after redownload
- **WHEN** the force redownload completes successfully
- **THEN** the normalization pipeline runs against the freshly downloaded raw entry and commits a fresh normalized entry

#### Scenario: Old pipeline versions are not deleted
- **WHEN** force redownload runs for a dependency
- **THEN** only the entry matching the current pipeline version is deleted; old versions such as `norm-v0-*` remain untouched

### Requirement: Temp Directory Cleanup
All temp directories (`_tmp_UUID`) created during normalization MUST be cleaned up on every exit path (success, failure, cancellation). After each pipeline invocation, no orphaned temp directories SHOULD remain in the CAS working area.

#### Scenario: Cleanup on success
- **WHEN** the normalization pipeline completes successfully
- **THEN** the temp directory is replaced by the atomic move and no orphaned `_tmp_*` directory remains

#### Scenario: Cleanup on failure
- **WHEN** the normalization pipeline fails during execution
- **THEN** the system cleans up the partially-written temp directory

#### Scenario: Cleanup on cancellation
- **WHEN** the normalization pipeline is cancelled
- **THEN** the system cleans up the partially-written temp directory

### Requirement: Testing — Unit, Integration, and Edge Coverage
The normalization change SHALL add 16 tests covering per-step behavior, pipeline integration, mandatory constructor wiring, cache boundaries, forced refresh, VCS subdirectory key collisions, preservation of non-hoisted source content, `.jar` pruning, and failure edge cases. Step tests SHALL use synthetic directory trees created in `@TempDir` and verify preconditions, correct file deletions, correct moves, and edge cases.

#### Scenario: Step applies correctly
- **WHEN** a step's `appliesTo()` returns true and `apply()` executes
- **THEN** the expected files/directories are created, moved, or deleted

#### Scenario: Step skips when not applicable
- **WHEN** a step's `appliesTo()` returns false
- **THEN** `apply()` is never invoked and the directory tree is unchanged

### Requirement: Testing — Golden-File Fixtures
Complex steps (VcsBlacklistStep, TargetedPruningStep, StructuralReorganizationStep) SHALL use golden-file fixtures: predefined input directory structures stored as reference snapshots, with assertions comparing output trees against expected outcomes. **Note:** Golden-file fixtures MUST use pinned dependency coordinates or synthetic directory trees so they do not become non-deterministic.

#### Scenario: Golden file matches
- **WHEN** the pipeline output tree is compared to the golden fixture
- **THEN** the diff is empty (all files match expected structure)

#### Scenario: Deterministic golden file output
- **WHEN** the same golden-file input is processed multiple times
- **THEN** the output is identical across runs (no time-stamps, random metadata, or network-dependent content)

### Requirement: Testing — Pipeline Integration
A pipeline integration test SHALL execute the complete step list (steps 1–7) against realistic synthetic source trees mimicking actual ORT-extracted sources, verifying end-to-end cleanup correctness.

#### Scenario: Full pipeline cleans mixed noise
- **WHEN** a synthetic tree containing VCS dirs, IDE configs, compiled files, and ecosystem noise is processed
- **THEN** the final output contains only relevant source files for the detected ecosystem

### Requirement: Testing — Ecosystem Integration Tests
Integration tests SHALL perform real ORT downloads for each supported ecosystem (NPM, Maven/JAR, Gradle, Cargo, Go, Python sdist) and verify the normalized output meets expectations: wrapper stripped, irrelevant directories absent, source layout correct.

#### Scenario: NPM download normalized
- **WHEN** lodash is downloaded via ORT and normalized
- **THEN** the wrapper directory is stripped and `node_modules/` is absent

#### Scenario: Maven sources JAR normalized
- **WHEN** commons-lang3 sources JAR is downloaded via ORT and normalized
- **THEN** the output has a flat, expected Java package layout

#### Scenario: Cargo crate normalized
- **WHEN** serde is downloaded via ORT and normalized
- **THEN** the crate wrapper is stripped and `target/` is absent

### Requirement: Deferred Items
The system SHALL NOT implement KMP cross-artifact deduplication (step 8 of NORMALIZATION.md) or KMP platform suffixing. These items are explicitly deferred to a separate roadmap item and SHALL be documented as such in any relevant error messages or status outputs.

#### Scenario: KMP dedup is not executed
- **WHEN** the pipeline processes a KMP dependency with shared commonMain sources
- **THEN** no cross-artifact deduplication occurs; sources remain per-platform

