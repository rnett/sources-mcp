## Why

Kotlin Multiplatform (KMP) libraries publish one common source artifact plus target-specific artifacts. When a consumer resolves a target such as JVM, ORT can resolve both the common artifact and its platform artifact. The current session-view assembly links every artifact independently, so identical source files appear twice in the view and in search results. Phase 2a already normalizes each dependency independently, but cross-artifact deduplication requires the complete resolved package set available during view assembly.

This change implements the deferred cross-artifact portion of `NORMALIZATION.md` section 4.C while preserving immutable CAS entries and the server's source-availability contract.

## What Changes

- Add lazy KMP platform-suffix detection over the in-memory resolved package list so non-KMP projects incur no additional filesystem I/O.
- Pair platform artifacts with common artifacts by group, base name, and a maintained list of known KMP platform suffixes.
- Compare paired normalized CAS trees by byte-for-byte content hash, independent of relative path.
- Omit platform files whose content matches any file in the common artifact, irrespective of relative path.
- Expose platform files that collide by path but differ in content under a platform-suffixed name such as `Actuals.jvm.kt`.
- Add a per-artifact link plan that preserves the directory-junction fast path for unaffected artifacts and materializes affected platform artifacts with per-file links.
- Add a Windows fallback that copies all retained files for affected constructed-directory artifacts when per-file links are unavailable.
- Add a bounded, access-ordered in-memory cache keyed by common normalized CAS key, platform normalized CAS key, and platform label, with `computeIfAbsent` concurrency and content-driven invalidation.
- Fail open for pair-specific errors: link both artifacts as before and emit a sanitized warning containing dependency coordinates rather than absolute paths.
- Keep `DependencySourcesDownloader`, ORT resolution, `ViewDependency`, `manifest.json`, and MCP-client-visible tool signatures unchanged unless required by internal dependency injection.

## Capabilities

### New Capabilities

- `kmp-cross-artifact-dedup`: Content-based deduplication and platform suffixing for KMP common/platform artifact pairs during session-view assembly.

### Modified Capabilities

- `view-assembly`: View assembly gains a pre-symlink planning step that can omit duplicate platform files, rename differing collisions, and choose between directory junctions and constructed per-file link directories. This capability now owns the view-level planning and materialization decisions.
- `normalization-pipeline`: The normalized CAS output from Phase 2a becomes the read-only input to cross-artifact comparison; no per-dependency normalization behavior changes. This capability remains responsible for producing the immutable normalized entries consumed by view assembly.

## Impact

- **NEW**: Internal KMP suffix registry, pair resolver, content-dedup calculator, dedup result and artifact-link-plan data types, bounded cache, and tests.
- **MODIFY**: `SourcesViewService` to perform lazy detection, pair planning, cache-backed content comparison, fail-open handling, and link strategy selection.
- **MODIFY**: The existing per-dependency view-linking path to support constructed directories with per-file links and Windows copy fallback.
- **UNCHANGED**: `DependencySourcesDownloader` behavior, normalized CAS immutability, ORT resolution, `ViewDependency`, `manifest.json` required fields, and MCP client-visible tool signatures.
- **TEST**: Unit coverage for suffixes, pairing, hashing, suffix naming, cache behavior, concurrency, and failure handling; integration and golden-file coverage for KMP views, search results, Windows link behavior, and non-KMP regression behavior.
- **DOCUMENTATION**: Update the relevant skill and tool descriptions when the behavior becomes supported; run the tool metadata update only if tool metadata changes.
