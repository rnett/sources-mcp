# Tasks: Tool Documentation Auto-Generation

## Phase 1: Registry Extraction & Baseline Validation
- [x] Implement `ToolRegistry.metadata` and `ToolRegistry.defsFor(viewService)` split.
- [x] Implement `ToolRegistryMetadataTest`: verifies static metadata entries.
- [x] Implement `ServerToolsMatchRegistryTest`: ensures `SourcesMcpServer` served tools match `ToolRegistry` metadata.
- [x] Implement `ToolRegistryErrorCodesTest`: verifies reachable error codes per tool.
- [x] Implement `ExampleValidityTest`: verifies curated examples satisfy JSON schema and `ProjectRootValidation` (using `platformAbsoluteProjectRoot()` helper).

## Phase 2: Generator Core & Golden Verification
- [x] Implement `UpdateTools` rendering logic for tool pages.
- [x] Implement `UpdateToolsRenderTest`: asserts full-page markdown matches curated golden files (including deterministic Example block).
- [x] Seed `docs/tools/*.md` golden files.

## Phase 3: Gradle & MkDocs Wiring
- [x] Create `:updateToolsList` task (Gradle).
- [x] Create `:verifyToolsList` task (Gradle).
- [x] Wire `:updateToolsList` to produce output in `outputs.dir` and `docs/tools/`.
- [x] Add `:check` dependency on `:verifyToolsList`.
- [x] Update `mkdocs.yml` with lexical navigation entries for generated tools.
- [x] Create `docs/tools/two-tool-workflow.md` (manual page with links to generated tools).

## Phase 4: Enforcement & Project Gates
- [x] Implement `VerifyModeTest`: asserts project is in verify mode during CI.
- [x] Validate project gates: `./gradlew test integrationTest`, `./gradlew check`, `mkdocs build --strict`, `compileIntegrationTestKotlin`.
- [x] Implement `ServedMetadataParityTest`: fails if `toSdkSchema` drops any field.

## Follow-up Tasks
1. Define LLM metadata format
2. Embed `Error:` or `Hint:` prefixes in the generated `When` hint text
