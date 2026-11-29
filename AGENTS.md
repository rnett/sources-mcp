# Sources MCP Project Memory

This repository contains a Model Context Protocol (MCP) server written in Kotlin, providing access and searching for dependency sources.

WE ARE BOOTSTRAPPING THE PROJECT - it's not complete, doesn't do everything described here yet, and does not care about backwards compatability.
What isn't built yet is marked as not built in `design/`.

Before changing a feature, read `design/README.md` and the feature's folder (`design/<feature>/`), and its parent's folder when it's a sub-feature; read `design/invariants.md` before changing code.

## Primacy Zone: Fundamental Mandates

1. **Security & Secrets**: NEVER log, print, or commit API keys, secrets, or .env contents.
2. **Source Control**: ALWAYS add changes to Git for persistence, but NEVER create commits or push unless explicitly instructed.
3. **Tool Preference**: ALWAYS prefer Gradle MCP tools (`gradle`, `inspect_build`, etc.) over raw shell execution of `./gradlew`.
4. **Verification**: NO CHANGE OR WORK ITEM IS COMPLETE WITHOUT ENSURING THAT THE RELEVENT TESTS PASS, and that there is sufficient test coverage. Use `test` for most changes; `check` or `integrationTest` for wider impacts or features that
   need full integration tests (e.g. the repl).
5. **Tool Metadata**: After modifying tool descriptions or structure in Kotlin source code, MUST run `./gradlew :updateToolsList` to sync auto-generated documentation (`docs/tools/*.md`).
6. **Agent Documentation**: Behavior and features MUST be documented in tool descriptions AND skills to be considered "existing".

---

## Testing & Dependency Management Mandates

- **Testing**: Use **Power Assert** for rich failure messages (avoid overly nested assertions to prevent compiler crashes). Reuse class-level test resources for speed. When asserting on the output of an MCP tool that passes through a
  service layer, verify the final re-rendered format (e.g., `Project: :path`) rather than the raw task output format (e.g., `PROJECT: :path`) to prevent false negatives caused by formatting layers.
- **NPM Workspaces and ORT Detection**: When testing NPM workspaces with ORT, ensure each sub-package has a `package-lock.json` (even if empty `{}`) to guarantee they are correctly identified as individual projects.
- **KMP Target Configuration for ORT**: For Kotlin Multiplatform dependency resolution testing with ORT, configure the `kotlin { ... }` block with explicit targets such as `jvm()`, `js(IR) { browser() }`, and `wasmWasi { nodejs() }`.
- **Automated Gradle Multi-Module Setup**: The standard approach for testing multi-module resolution in ORT involves a root `settings.gradle` file with `include(":module")` statements and corresponding subdirectories, each containing its
  own `build.gradle`.
- **NPM and ORT Testing**: When testing NPM projects with ORT, always provide a valid `package-lock.json` or configure `legacyInstall = true` in `AnalyzerConfiguration` to use `npm install` instead of `npm ci` (which requires a synchronized
  lockfile).
- **Cargo and ORT Testing**: Cargo project detection and resolution in ORT requires both a `Cargo.lock` file and a valid target (e.g., `src/lib.rs` or `src/main.rs`) to prevent `cargo metadata` failures.
  readability when dealing with complex build configurations.

- **Mocking & Future-Proofing**: When refactoring service interfaces mocked in many tests, prioritize using a **data class for parameters** (e.g., `DependencyRequestOptions`). This avoids "boolean blindness" and allows adding new
  configuration flags with defaults without breaking existing test call sites.
- **MCP Design**: Return structured Markdown for LLM reasoning. Use Tooling API for stability. MCP tool descriptions must be self-sufficient enough for standalone use, while skills remain the primary "agentic" interface.
- **Ambiguity Reporting**: Use "exact match -> unique prefix match -> ambiguous prefix match" flow for lookup tools.

- **Integration Test Inclusion Rule**: When running the full test suite (e.g., before submitting a change or after completing a set of code changes), ALWAYS run both `./gradlew test` AND `./gradlew integrationTest`. Do not defer integration tests — run them together with unit tests as `./gradlew test integrationTest`, not just `./gradlew test` alone. Integration tests catch issues unit tests cannot, and skipping them is not acceptable final verification.

---

### General Mandates
- **Research First**: ALWAYS research correct implementation/API usage (especially Kotlin Scripting) before attempting code changes.
- **Rubber Ducking**: Document findings and "think out loud" when stuck.

---

## Build & Test Commands

- **Build All**: `./gradlew build`
- **Run Fast Tests**: `./gradlew test` (Targeted testing is preferred).
- **Run All Tests**: `./gradlew test integrationTest`
- **Quality Check**: `./gradlew check` (Linting + All tests)
- **Update Tools**: `./gradlew :updateToolsList` (Mandatory after metadata changes)
