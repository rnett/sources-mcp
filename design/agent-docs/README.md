# agent-docs

What tells an agent, and the developer behind it, how to use the server: the tool descriptions an MCP client shows the agent, the bundled skill, and the docs site. An agent reads the descriptions every session. The skill and site are read when the agent or developer wants the workflow.

## What it does

- **Tool descriptions.** Each tool's description is written to stand alone. It says what the tool does, what it returns and its side effects, with annotations that match. The served descriptions are the primary interface.
- **The skill.** `src/main/skills/read-dependency-sources/SKILL.md` describes the workflow: call `read_dependency_sources`, search `sourcesRoot` with tools that follow links, use `check_dependencies` for freshness, and `show_active_config` for config questions. The `zipSkills` task packs `src/main/skills/` into `skills.zip`, which ships as a resource in the jar.
- **The docs site** (MkDocs, `docs/`).
  - A landing page, the architecture overview, the skills page, and the hand-written workflow page `docs/tools/two-tool-workflow.md`.
  - `mkdocs build --strict` is the only automated link check.
  - Each page opens with a bootstrapping banner and a status table.
- **Generated per-tool pages.** One page per served tool, `docs/tools/<name>.md`, holding the verbatim description, a parameter table (name, type with any other schema keywords, required, default, description, recursing into arrays and objects) and the annotation hints. `UpdateTools.kt` renders them from the tools `SourcesMcpServer` actually registers, so there is no second copy of the metadata. `:updateToolsList` writes them, and `:verifyToolsList`, part of `check`, fails with one `::error file=…` line per problem when a page differs from its render or `mkdocs.yml` has no nav line for it. Pages for removed tools aren't detected; they're deleted by hand.

## Not this

- No worked usage examples in tool descriptions. They narrow how an agent uses a tool.
- No link-checker tool (the owner's decision).

## Where it's heading

Nothing recorded beyond the generated pages above.
