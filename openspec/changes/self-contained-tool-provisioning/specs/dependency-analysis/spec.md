# Dependency Analysis Spec

## ADDED Requirements

### Requirement: Dev-Scope Pattern Mapping (New)

The system SHALL maintain a documented pattern table of named "development" scopes per ecosystem (NPM: `devDependencies`; Gradle: `testImplementation`/`testRuntimeOnly`/`testCompile` and variants, `developmentOnly`, `testFixtures*`; Maven: `test` and by convention `provided`/`system`) used for consistent dev-scope filtering, and SHALL NOT claim a named Pip dev scope — Pip dev handling is via `python-inspector` markers/extras only.

#### Scenario: Named-scope ecosystems filter consistently
- **WHEN** a "dev-scope" is requested for NPM, Gradle, or Maven
- **THEN** only the development dependencies matching the pattern table SHALL be materialized, and requesting "production" SHALL exclude them.

#### Scenario: Pip has no named dev scope
- **WHEN** Pip fixtures are used to verify dev handling
- **THEN** they SHALL exercise explicit extras/markers via the provisioned `python-inspector`, and Pip SHALL NOT be claimed in the named dev-scope isolation table.
