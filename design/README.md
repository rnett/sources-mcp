# sources-mcp

sources-mcp is a local MCP server. It gives a coding agent the source code of a project's dependencies as a plain directory tree, so the agent can read and search it with the tools it already has. It is still being bootstrapped, and backwards compatibility doesn't matter yet.

## Who uses it

The user is an AI coding agent, working for a developer inside an MCP client. It is used mid-task: the agent wants to know how a library function behaves, what a plugin's API looks like, or why a dependency throws. It wants the real source, not decompiled bytecode or a guess from memory. It calls one tool, gets a path, and searches that path with `rg --follow` or `fd --follow`.

The developer installs the server (stdio, launched by the client). Sometimes they shape what it finds by editing ORT config files on disk. They rarely talk to the server directly.

## What it is for, and what it isn't

It's plumbing, not search. Agents already have good search tools, so the server's job is to make a dependency's source exist on disk, de-noised and laid out predictably. Searching it is the agent's job. The filesystem is the source of truth, and the tools are verbs that make it current.

It isn't a package manager, a build tool or an index. It never modifies the project it reads, apart from what ORT's analysis itself does.

## Principles

- **High signal, low noise.** Every file left in a view costs the agent context, so build output, minified code, lockfiles, docs sites and duplicates are removed. Original source is preferred over transpiled output.
- **A partial answer beats none.** One dependency that can't be downloaded doesn't fail the call. The view is returned with that dependency listed as failed.
- **Errors are for agents.** Every error has a stable code and a hint saying what to do, and no message leaks an absolute filesystem path.
- **Secure by default.** Nothing that executes project code (Python `setup.py`) runs unless the developer opts in through ORT config.
- **Local and single-user.** It's a dev tool running beside an agent, though several server processes may share one working directory.

## Things and words

- **Project root.** The absolute path of the project whose dependencies are wanted. Every tool takes one.
- **Scope.** A dependency scope as ORT reports it (`compileClasspath`, `runtime`, `dependencies`…), and filtering uses these. Synthetic `build:` scopes (`build:gradlePlugins`, `build:mavenExtensions`) hold build-tool dependencies that ORT doesn't report.
- **View** (session view). A directory, `cache/views/<uuid>/sources/` in the working directory, holding one link per dependency laid out as `{ecosystem}/{namespace}/{name}/{version}`, plus a `manifest.json` describing what's in it. `sourcesRoot` is the path an agent searches. See [source-views](source-views/README.md).
- **CAS.** The shared store of downloaded sources, keyed by content, in raw and normalized form. Views link into it. See [cas](cas/README.md).
- **Normalization.** What turns a raw download into the tree an agent sees. See [normalization](normalization/README.md).
- **ORT.** The OSS Review Toolkit, used as a library to detect package managers, resolve dependencies and download sources. See [dependency-analysis](dependency-analysis/README.md).
- **Working directory.** Where the CAS, views and caches live: `SOURCES_MCP_WORKING_DIR`, which defaults to `~/.mcps/rnett-sources-mcp`.

## Features

- [source-views](source-views/README.md): the tools that give an agent a view and keep it fresh (`read_dependency_sources`, `check_dependencies`, `sync_dependencies`).
- [dependency-analysis](dependency-analysis/README.md): finding a project's dependencies across ecosystems, including build-tool dependencies. Sub-features: [ort-config](dependency-analysis/ort-config/README.md), and [tool-provisioning](dependency-analysis/tool-provisioning/README.md) (not built).
- [normalization](normalization/README.md): de-noising and laying out each dependency's source. Sub-feature: [kmp-dedup](normalization/kmp-dedup/README.md).
- [cas](cas/README.md): downloading once, sharing across projects, reclaiming disk.
- [agent-docs](agent-docs/README.md): what tells an agent how to use the server (tool descriptions, the bundled skill, the docs site).

## Where it's heading

- **Every ecosystem ORT supports**, eventually, including the ones that need extra helper tools (Python, NuGet, Mix, Bazel). That depends on [tool-provisioning](dependency-analysis/tool-provisioning/README.md), which is not built and is blocked upstream.
- **Build-tool dependencies straight from ORT.** Today the server discovers them itself. An upstream ORT change would report them as a `buildscript:` scope.
- **Maybe, one day, search on the server.** It is deferred. Agents search with their own tools today, and that's the principle. Server-side indexing comes back only if agent-side search proves insufficient.
- **Maybe, a view linked into the project** (for example a `.dependencies/` symlink), so an agent finds sources without calling a tool. It was deferred when the external view was chosen, not rejected.

## Decisions

- **Stdio only** (2026-07-27). The server speaks MCP over stdio only, and the client launches it. Gains: no port, no auth, no lifecycle beyond the client's. Costs: no shared server across clients. Deferred: an HTTP/SSE transport.
- **ORT as a library** (2026-04-02). Dependency detection, resolution and downloading go through ORT's components, called in-process, not its CLI. `gradle-inspector` is preferred over the legacy `gradle` manager, and the `Unmanaged` manager is always filtered out. Gains: many ecosystems for free, and one data model. Costs: coupling to ORT's internals and upgrade churn. Core and plugin versions must move together.
- **Apache-2.0** (2026-08-06). The project is licensed under Apache License 2.0, `Copyright 2026 Ryan Nett`. This was the owner's choice. Rejected: MIT.
- **User docs carry a status table** (2026-08-06). README, `docs/index.md`, CONTRIBUTING and `docs/architecture.md` each open with a bootstrapping banner and a status table, using the closed vocabulary Operational / Evolving / Planned / DEFERRED. Nothing not built is described as complete. Gains: a reader never mistakes a plan for a feature. Costs: tables to keep current. Rejected: a link-checker tool, which the owner decided against, so `mkdocs build --strict` is the only automated link gate.
