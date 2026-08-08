# Phase 2 ORT PR — Implementation Notes

> Preserved from the removed `reports/build-provenance-ort-pr.md`. This change depends on
> `dependency-analysis-foundations` for the dependency-analysis options/config plumbing and
> is decoupled from the `self-contained-tool-provisioning` (blocked tool-provisioning)
> feature (which is blocked on upstream ORT tool-resolution support,
> oss-review-toolkit/ort#12279). Phase 1 (internal direct-artifact discovery, tasks §1–§5)
> is independent of ORT and its prerequisite plumbing is owned by `dependency-analysis-foundations`.
> Phase 2 (full transitive provenance) requires a SEPARATE upstream ORT change
> (`buildscript:`-scope support) and is tracked as milestone task **6.1** in `tasks.md`.
> Keep this surface in sync with that task.

## Why internal-only implementation is limited

Full transitive resolution of build dependencies cannot be done inside `sources-mcp` because:
1. **Configuration Isolation**: ORT's `OrtModelBuilder` iterates primarily over
   `project.getConfigurations()` filtered by `isRelevant`; it does not handle the `buildscript`
   configuration context, which is logically separate from the project dependency graph.
2. **Gradle Daemon Complexity**: Resolving transitive build-script deps typically requires a
   running Gradle daemon or a complex `init.gradle` script to expose the build-script classpath —
   violates the lightweight, non-invasive analyzer goal.
3. **Maven Extension Blind Spot**: ORT's `Maven.kt`/`MavenSupport.kt` only walk `dependencyGraph`
   children; they do not treat `.mvn/extensions.xml` or the POM `<build><plugins>` section as roots
   for transitive analysis.

Phase 1 (internal) deliberately does only direct-artifact discovery to avoid these unstable
daemon interactions; Phase 2 moves full transitive resolution into ORT.

## Scope naming contract (must not diverge)

- Internal canonical prefix is `build:` (`build:gradlePlugins`, `build:mavenExtensions`).
- ORT ecosystem uses `buildscript:` as the natural upstream prefix in `GradleModel`/`OrtModelBuilder`.
- The ORT PR MAY emit `buildscript:`; the server SHALL treat upstream `buildscript:` as an
  **alias/mapping** for internal `build:` scopes — not a change to the internal contract
  (Invariant #32). This mapping is documented in `design.md` / `proposal.md`.

## Required ORT core changes

1. **Gradle Model Enhancement** — File: `OrtModelBuilder.kt` (and associated model builders).
   Modify configuration iteration to explicitly include the `buildscript` configuration so that
   `buildscript { dependencies { ... } }` are first-class dependencies.
2. **Model-Level Scope Introduction** — File: `GradleModel.kt`. Introduce a new scope/prefix
   (e.g. `buildscript:`) for build-script-context dependencies; analyzer distinguishes a
   project-level `implementation` dep from a `buildscript` dep. Upstream `buildscript:` is
   alias-mapped to internal `build:`.
3. **Maven Extension Awareness** — Files: `Maven.kt`, `MavenSupport.kt`. Extend dependency
   discovery to read `.mvn/extensions.xml` and the POM `<build><plugins>` section; treat build
   extensions as roots for transitive resolution.

## Proposed test plan for the ORT PR

1. **Gradle Buildscript Test**: project with a `buildscript` block containing a specific versioned
   artifact; verify the artifact and its transitive deps appear in ORT output.
2. **Maven Extension Test**: project with a custom `.mvn/extensions.xml`; verify the extension
   artifact is identified and its transitive closure resolved.
3. **Scope Verification**: assert build-time deps are tagged with upstream `buildscript:` scope
   (alias-mapped to internal `build:`) and do not leak into primary `compile`/`runtime` scopes.
