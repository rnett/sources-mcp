# normalization

What turns a dependency's raw download into the tree an agent searches. The aim is high signal, low noise: every file left in a view costs the agent context, and every duplicate is a false hit in its searches. It runs once per dependency, when the dependency first enters the CAS.

## What it does

Each raw download is normalized into its own CAS entry, `norm-v1-<rawCasKey>`. The raw form is kept beside it. Views link to the normalized entry. The steps run in this order, and none can be skipped:

1. **Flatten.** Extract the archive. If it holds one top-level directory (an npm `package/`, a Python sdist's `<name>-<version>/`, a crate's or Go module's wrapper, a GitHub zip), lift its contents up a level.
2. **Isolate the module (VCS sources).** When the source is a monorepo checkout and ORT names a subdirectory, keep only that subdirectory.
3. **Prune globally.** Remove these everywhere:
   - VCS metadata (`.git/` and friends) and IDE configs.
   - CI files, and build wrappers and config (`gradle/`, `.mvn/`, `gradlew`, `mvnw`, `.bsp/`, `.kotlin/`).
   - Compiled objects and bytecode, including `.class`, `.pyc`, native libraries and jars.
   - Minified JS and CSS, and sourcemaps.
   - Media and binary blobs.
   - Local environments (`node_modules/`, `venv/`, `.tox/`, `vendor/`).
   - Coverage and test reports.
4. **Detect the ecosystem** from manifest files. When several match, the priority is JVM > NPM > Python > Cargo > Go.
5. **Prune repository extras (VCS sources).**
   - Removed: docs and website dirs, examples and demos, heavy test data (`fixtures/`, `__snapshots__/`, `mocks/`), internal scripts and tooling, design assets, and lockfiles.
   - Kept: test sources and base manifests (`package.json`, `Cargo.toml`).
6. **Prefer original source.** When authored source is present, drop the transpiled or built output.
   - TypeScript source drops `dist/`, `lib/`, `build/` and `out/`.
   - Python drops `*.egg-info/`, `build/` and `dist/`, and a wheel drops `*.dist-info/`.
   - Cargo drops `target/`.
   - JVM drops `build/` and `out/`.
   - If only transpiled JS was published, it's kept, minus minified files and sourcemaps.
7. **Reorganize JVM sources (VCS sources).** Hoist standard source roots (`src/main/{java,kotlin,scala,clojure}`, `src/commonMain/kotlin`) to the root, so the layout matches a `-sources.jar` (`com/foo/Bar.kt`). A KMP platform source set gets its platform in the file name (`Actuals.jvm.kt`). Other `src/` content is kept.

A `-sources.jar` is already clean and passes through almost untouched. Cross-artifact duplicates in Kotlin Multiplatform libraries are handled when the view is built, not here: see [kmp-dedup](kmp-dedup/README.md).

## Not this

- No changes to a normalized entry after commit. Changing what normalization does means a new `norm-vN-` prefix, not rewriting entries.
- No allowlist of "source" file extensions. Pruning is by blacklist, so `.proto`, `.sql` and templates survive.

## Where it's heading

- Possibly an automatic pipeline-version bump when the rules change. Today the `norm-v1-` prefix is bumped by hand.

## Notes

None.
