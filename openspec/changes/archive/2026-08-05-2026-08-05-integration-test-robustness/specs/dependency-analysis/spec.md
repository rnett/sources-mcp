## MODIFIED Requirements

### Requirement: Dependency Analysis Execution

The `DependencyAnalyzer` SHALL run the OSS Review Toolkit (ORT) Analyzer against a provided project directory and return an `OrtResult` representing the dependency graph. The analyzer's supported package-manager factory selection SHALL contain every factory in `PackageManagerFactory.ALL` except the one whose descriptor id is `Unmanaged`, and MUST NOT hardcode a narrower set. The analyzer SHALL reject a non-empty project root that contains no supported manifests with the exact path-free message `projectRoot contains no supported projects`; the `Unmanaged` manager MUST NOT cause such a directory to be reported as a project.

#### Scenario: Analyze Supported Project

- **WHEN** a valid project directory (e.g., Gradle, NPM) is analyzed
- **THEN** the analyzer returns an `OrtResult` containing the project metadata and dependency graph

#### Scenario: Analyze Unsupported or Empty Directory

- **WHEN** an empty directory or a directory without supported package manager manifests is analyzed
- **THEN** the analyzer throws an `IllegalArgumentException` with the exact path-free message `projectRoot contains no supported projects`; the full project root SHALL appear only in server-side log output

#### Scenario: Supported factory selection excludes only Unmanaged

- **WHEN** the analyzer's supported package-manager factory selection is inspected
- **THEN** it is set-equal to `PackageManagerFactory.ALL` minus the `Unmanaged` factory and contains key ecosystem factories (e.g., Gradle, NPM, Maven, Cargo, Go, Pip)

#### Scenario: Directory with only non-manifest files is rejected

- **WHEN** a directory containing only non-manifest files (e.g., a `README.txt`) is analyzed
- **THEN** `ProjectAnalysisException.NoSupportedProjects` is thrown with the exact path-free message `projectRoot contains no supported projects`, and the `Unmanaged` manager does not cause the directory to be reported as a project

#### Scenario: Same directory gains a manifest (positive control)

- **WHEN** the same directory gains a `build.gradle`
- **THEN** a Gradle project is detected

### Requirement: Caching Dependency Results

The `DependencyCacheService` SHALL cache the results of dependency analysis based on a SHA-256 hash of the managed files' contents to speed up subsequent runs on unchanged projects. It MUST only hash actual files, ignoring any directories that might be erroneously included in the `ManagedFileInfo`. The cache key SHALL hash only actual files: directory entries in `ManagedFileInfo` MUST NOT affect the key. The cache key SHALL be invariant to input ordering (files hashed sorted by absolute path, managers sorted by descriptor id).

#### Scenario: Cache Hit

- **WHEN** the same project directory is analyzed multiple times without changes
- **THEN** the analyzer retrieves the `OrtResult` from the cache instead of re-running ORT

#### Scenario: Cache Miss on File Modification

- **WHEN** a managed file (e.g., `pom.xml`) is modified
- **THEN** the analyzer re-runs ORT and updates the cache with the new result

#### Scenario: Directory entries do not affect the key

- **WHEN** a manager's file list gains or loses directory entries
- **THEN** the SHA-256 key is unchanged relative to the file-only list

#### Scenario: Directory-only entries equal the empty list

- **WHEN** a manager's entries are directories only
- **THEN** the key equals the key for that manager with an empty file list

#### Scenario: Key is invariant to file order

- **WHEN** the same files are supplied in reversed order
- **THEN** the key is identical
