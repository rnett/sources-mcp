# kmp-dedup

How a Kotlin Multiplatform library appears in a view without the same file showing up twice. KMP publishes a common artifact (`kotlinx-coroutines-core`) and per-platform artifacts (`kotlinx-coroutines-core-jvm`), and a project resolves both. Without dedup, every shared file would be a duplicate hit. Part of [normalization](../README.md).

## What it does

- **Pairing.** When a view is built, each platform artifact is paired with its common artifact by name. The platform suffix is matched on the longest suffix (`-jvm`, `-js`, `-wasm-js`, `-iosarm64`…).
- **Dedup.** The common artifact is linked whole. From the platform artifact, every file whose bytes match any file in the common artifact is left out.
- **Collisions.** A platform file with the same name as a common file, but different bytes, is linked with the platform label before its extension (`Actuals.kt` becomes `Actuals.jvm.kt`, and `README` becomes `README.ios-arm64`).
- **Fail open.** If one pair can't be compared, both artifacts are linked unchanged, and only their coordinates are logged.
- **Caching.** Results are cached in memory, up to 100 pairs, and reused across views.
- **No cost for others.** A project with no KMP-suffixed dependencies pays nothing: a name check skips pairing entirely.
- **Metadata configurations.** Gradle `*DependenciesMetadata` configurations are not used to resolve the dependency graph, because they only add redundant entries.

## Not this

- No change to CAS entries. Dedup decides only what is linked into a view.
- No platform-to-platform dedup (jvm against js). Only common against platform.
- No pairing inferred beyond the known suffixes, and no pairing from Gradle metadata.

## Where it's heading

Nothing recorded.

## Notes

None.
