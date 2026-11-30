# dependency-analysis

Finding out which dependencies a project has, with their scopes and where each one's source can be fetched. Every view starts here. The agent only sees the result: which libraries are in the view and under which scopes.

## What it does

- **Detection.** ORT detects every package manager in the project (all of ORT's managers except `Unmanaged`) and resolves the dependency graph. The project's managed files are scanned once per sync. The analysis result is cached per managed-files hash.
- **Build-tool dependencies.** These are libraries the build itself uses, which ORT doesn't report.
  - For Gradle, the server always runs `gradle buildEnvironment` and adds the buildscript classpath under the `build:gradlePlugins` scope. It runs online by default, and `SOURCES_MCP_BUILD_ENV_OFFLINE` makes it offline. The timeout is 90s (`SOURCES_MCP_BUILD_ENV_TIMEOUT_MS`).
  - For Maven, plugins and extensions go under `build:mavenExtensions`.
  - The source of each build-tool dependency is fetched from its `-sources.jar`. Gradle buildscript dependencies are fetched from the Gradle Plugin Portal's Maven repository (`https://plugins.gradle.org/m2/`), which serves the plugins it hosts and redirects everything else to Maven Central. Maven plugins and extensions are fetched from Maven Central. Plugins resolved from a private or other repository the build declares are not found there and end up in `failedDependencies`.
  - A failure here (including a timeout or a non-zero `buildEnvironment` exit) never fails the sync: it becomes a warning in `structuredContent`. An empty buildscript classpath produces no `build:` scope at all.
- **Python `setup.py`.** It is refused unless the developer enables pip's insecure mode in ORT config, because running it executes project code.
- **Supported ecosystems.** This is what the tests prove end to end, from analysis through a normalized view:

  | Support | Ecosystems |
  |---|---|
  | Full | Gradle, Maven, NPM, Cargo, Go, Bundler, Composer, Pub, SBT, Stack, Bower, Conan, Gleam, and bare git sources |
  | Analysis only | Python (PIP): needs `python-inspector` on the host |
  | Not yet | NuGet, Mix, ReBar3, Bazel (need helper tools, see [tool-provisioning](tool-provisioning/README.md)); Carthage, CocoaPods, SwiftPM (macOS only) |

  Bower needs the `bower` CLI and Conan the `conan` CLI on the host. Gleam needs no CLI when the project has its `manifest.toml` lockfile; without it ORT runs `gleam deps download`. Conan also needs a lockfile configured through its `lockfileName` option, or `allow_dynamic_versions` set in ORT config. ORT creates Conan's default profile itself (`conan profile detect`) when the Conan home has none.

  The Bower and Conan tests (`BowerSyncIntegrationTest`, `ConanSyncIntegrationTest`) skip when their CLI is missing, so a local run without the tools proves nothing about them. CI installs both. Both last passed on 2026-11-29, on Windows with bower 1.8.14 and Conan 2.34.0 (empty Conan home), and have not yet run in CI.

  The server never claims "every ecosystem except Unmanaged". Git is a download mechanism here, not an ecosystem.

Sub-features: [ort-config](ort-config/README.md) (how the developer configures analysis), and [tool-provisioning](tool-provisioning/README.md) (not built).

## Not this

- No per-ecosystem resolvers of our own. If ORT can't analyze it, neither can we.
- No mutation of the process-wide `PATH` to help ORT find tools.

## Where it's heading

- Python, NuGet, Mix and Bazel analysis without the developer installing helper tools. See [tool-provisioning](tool-provisioning/README.md), blocked upstream.
- Build-tool dependencies reported by ORT itself, as a `buildscript:` scope. This needs an upstream ORT change: ORT only iterates project configurations, and doesn't read `.mvn/extensions.xml`. Our `build:` prefix stays canonical, with `buildscript:` as an alias. The Gradle half is requested in [oss-review-toolkit/ort#11638](https://github.com/oss-review-toolkit/ort/issues/11638), open since 2026-03-27. No issue exists for the Maven half.
- Possibly a scope-filter default that hides `build:` scopes, and a bounded cache for `buildEnvironment` results.

## Notes

- The project is on ORT 99.3.0, the latest release as of 2026-11-29.
