## MODIFIED Requirements

### Requirement: Bootstrapping Truthfulness
Documentation SHALL NOT imply that features marked `[todo]` in `AGENTS.md` or `DEFERRED` in `roadmap.md`/`GAP_ANALYSIS.md` (e.g., `search_sources`) are complete; it SHALL surface version `0.0.1-SNAPSHOT` and bootstrapping disclaimer prominently via banner + Status Table on every new doc (Decision 4), using the exhaustive inventory, the closed four-value status vocabulary, and normative Table 1 defined inline in this requirement.

Status vocabulary (Decision 7, closed — each Status SHALL be exactly one of): `Operational` — canonical behavior implemented and exercised via MCP protocol (evidence in `roadmap.md` and `openspec/specs/mcp-server-bootstrap/spec.md`); `Evolving` — implemented but with known remaining work; `Planned` — not yet implemented, marked `[todo]` in `AGENTS.md`; `DEFERRED` — explicitly deferred to agent-side (e.g., `search_sources`). Nuance (e.g. which sub-part is implemented) SHALL appear in Evidence or Reconciliation, not in the Status cell.

Exhaustive inventory (normative): exactly the 8 concepts carrying `[todo]` in `AGENTS.md:15,22,23,24,25,34,35,36` — Tool Metadata (`:15`), MCP Server (`:22`), Skills (`:23`), CAS (`:24`), Session View (`:25`), Immutable CAS Model (`:34`), Virtual Searching (`:35`), Isolated State (`:36`) — plus `search_sources` DEFERRED per `roadmap.md:129-130`. Evidence citations SHALL NOT use `AGENTS.md:8-15` as the inventory; `roadmap.md:158` SHALL NOT be cited as completed (use `roadmap.md:8` or omit). Stale-marker reconciliation: where a `[todo]` marker in `AGENTS.md` contradicts canonical evidence, the canonical evidence governs; the table SHALL cite both and note the reconciliation.

#### Table 1 — Normative Status Assignments (authoritative; duplicate verbatim, do not reinterpret)
| Capability | Status | Evidence | Reconciliation |
|---|---|---|---|
| Tool Metadata (`AGENTS.md:15`) | Operational | ToolRegistry.kt + UpdateTools.kt deterministic render/verify/write, docs/tools/{sync_dependencies,check_dependencies,read_dependency_sources}.md, mkdocs.yml explicit nav, AGENTS.md:15 wording | No stale marker; Operational reflects current state |
| MCP Server (`AGENTS.md:22`) | Operational | `roadmap.md:31` Phase 1 COMPLETE; `openspec/specs/mcp-server-bootstrap/spec.md:9` stdio transport; `roadmap.md:168` integration test robustness COMPLETE; `SourcesMcpServerKt` + tool registration | Reconciles stale `AGENTS.md:22 [todo]`; canonical evidence governs |
| Skills (`AGENTS.md:23`) | Evolving | `src/main/skills/read-dependency-sources/SKILL.md` exists and describes the coordinated three-tool workflow (`read_dependency_sources`, `check_dependencies`, `sync_dependencies`); only one skill artifact exists; per-skill/per-tool reference pages deferred to Phase 5 item 5; `build.gradle.kts:52` typo `src/mainskills` | Accurate framing: one skill artifact; describes three-tool workflow |
| CAS (`AGENTS.md:24`) | Evolving | `DependencySourcesDownloader.kt:115,146` atomic moves; `getCasKey`/`getNormalizedCasKey` (`norm-v1-<rawCasKey>`); `openspec/specs/source-downloading/spec.md`; `openspec/specs/cas-garbage-collection/spec.md`; `NORMALIZATION.md:83-84,96`; `roadmap.md:58,96` Phase 2a/2b COMPLETE; `roadmap.md:151` CAS cleanup COMPLETE | Sources half implemented; indices half deferred (Virtual Searching); overall Evolving |
| Session View (`AGENTS.md:25`) | Operational | `roadmap.md:126` `read_sources` COMPLETE; `roadmap.md:132` scope-aware `check_dependencies` COMPLETE; `SourcesViewService.kt` `sessionId`/`viewsDir`/`manifest.json`/junctions; `viewCache` keyed by `(projectRoot, scopes)` | — |
| Immutable CAS Model (`AGENTS.md:34`) | Evolving | `DependencySourcesDownloader.kt:115,146` immutable generational commit; `NORMALIZATION.md:96`; `openspec/specs/source-downloading/spec.md` atomic extraction; `AGENTS.md:34` [todo] framing | Sources immutability done; generational-index framing unverifiable; Evolving |
| Virtual Searching (`AGENTS.md:35`) | DEFERRED | `roadmap.md:129-130` `search_sources` DEFERRED "search remains agent-side"; `SKILL.md:16` "Search/index is unavailable"; `ReadSourcesTools.kt:31-32`; zero `MultiReader` usage in `src` | Correctly DEFERRED |
| Isolated State (`AGENTS.md:36`) | Evolving | `SourcesViewService.kt` per-sync unique `sessionId`; `viewCache`/`syncMutexes` keyed by `(projectRoot, scopes)`; `roadmap.md:148-149` cache boundedness not COMPLETE (remaining work); Invariants #16,22,23 | Wording "each tool call unique view" overstated; reuse via viewCache; Evolving |
| `search_sources` (`roadmap.md:129-130`) | DEFERRED | `roadmap.md:129-130` DEFERRED rationale "search remains agent-side"; `SKILL.md:16`; `ReadSourcesTools.kt:31-32` | — |

#### Scenario: Audit for overstated completeness and citation accuracy
- **WHEN** docs are reviewed against `AGENTS.md:15,22,23,24,25,34,35,36`, `roadmap.md:31,58,96,126,132,151,168,129-130`, `openspec/specs/mcp-server-bootstrap/spec.md:9`, and `GAP_ANALYSIS.md`
- **THEN** every inventory item plus `search_sources` appears in the Status Table of every new doc (`README.md`, `docs/index.md`, `CONTRIBUTING.md`, `docs/architecture.md`, `docs/skills.md` abbreviated) with a Status that is exactly one of {Operational, Evolving, Planned, DEFERRED} and an Evidence citation that materially supports that concept and status, `search_sources` is marked `DEFERRED` with rationale "search remains agent-side", stale markers are reconciled as specified, `roadmap.md:158` is not cited as completed, and no doc describes a `[todo]`/`DEFERRED` feature as complete.

#### Scenario: Deterministic example renders (docs)
- **GIVEN** ToolRegistry.metadata, **WHEN** page rendered, **THEN** Example block bytes equal the curated golden exactly.

#### Scenario: Served schema parity
- **GIVEN** ToolRegistry.metadata, **WHEN** SourcesMcpServer.connect() invoked, **THEN** each served tool's description, annotations, and recursive input schema exactly equals ToolRegistry metadata as verified by ServedMetadataParityTest.

#### Scenario: Error table parity
- **GIVEN** ToolRegistry for <tool>, **WHEN** doc rendered, **THEN** `## Errors` contains exactly the reachable codes with `When` equal to `ERROR_HINTS[code]` (ToolErrors.kt:38) plus per-tool clause.

#### Scenario: Generator produces deterministic per-tool markdown
- **WHEN** `ToolRegistry.metadata` has N entries (3 at ship: sync_dependencies, check_dependencies, read_dependency_sources), and `:updateToolsList` runs
- **THEN** `docs/tools/{name}.md` exists for each metadata entry (N files at ship listed above), each matches golden render (LF only, UTF-8 no BOM, trailing newline, lexical ordering, verbatim description, parameter/annotation tables), and a second run produces no git diff.

#### Scenario: Verify detects drift
- **WHEN** one generated file is hand-edited, and `:verifyToolsList` (or `./gradlew check`) runs
- **THEN** the task fails with `System.exit(1)` and one `::error file=docs/tools/<name>.md` diagnostic per drifted file; after re-running `:updateToolsList`, verify passes.

#### Scenario: Docs nav strict passes
- **WHEN** generated files and explicit mkdocs.yml nav, and `mkdocs build --strict` runs
- **THEN** it succeeds with zero warnings and no broken links/warnings, and Tools > Overview resolves to `two-tool-workflow.md`.
