# Proposal: Tool Documentation Auto-Generation

## Purpose
Automate the generation of tool-specific documentation pages in `docs/tools/*.md` directly from the server's `ToolRegistry`. This ensures that tool descriptions, parameters, annotations, and error codes remain perfectly synchronized with the source code, eliminating manual update errors and documentation drift.

## Goals
- Convert `ToolRegistry` metadata into standardized per-tool markdown pages.
- Implement deterministic rendering to enable golden-file verification.
- Provide a Gradle task `:updateToolsList` to generate pages and `:verifyToolsList` to detect drift.
- Maintain a strict, minimal surface for the generator (registry-driven, no complex logic).

## Non-Goals
- Generate `llms.txt` or `tools.json` for LLM tool-use discovery.
- Embed `Error:` or `Hint:` prefixes in the generated `When` hint text.
- Automatic metadata discovery from codebase (static `ToolRegistry` entries only).

## Follow-up Tasks
1. Define LLM metadata format
2. Embed `Error:` or `Hint:` prefixes in the generated `When` hint text
