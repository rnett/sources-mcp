# kmp-dedup decisions

- **Dedup at view time, before linking** (2026-07-29). Dedup is planned when the view is built, then the links are made. Gains: CAS entries stay immutable and shareable, and one artifact can pair differently in different projects. Rejected: dedup inside per-dependency normalization; dedup after linking.
- **Pairing by naming convention** (2026-07-29). Pairs are found by longest platform-suffix match on the artifact name. Gains: cheap, with no extra resolution. Rejected: pairing from Gradle module metadata.
- **In-memory cache of 100 pairs** (2026-07-29). The cache isn't persisted, and it misses naturally when a normalized CAS key changes. Rejected: a persistent cache.
- **Per-file links, with a copy fallback on Windows** (2026-07-29). A deduplicated platform artifact is linked file by file. Where a file link can't be made on Windows, the file is copied.
- **Fail open, and common-centric only** (2026-07-29). A pair that can't be compared is linked unchanged. Cancellation is never turned into fail-open success. Only common against platform is deduplicated.
