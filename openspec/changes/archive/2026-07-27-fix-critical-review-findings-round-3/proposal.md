## Why

The MCP server has accumulated 47 actionable issues from the third faceted code review (review-3.md), including critical compilation blockers, logic/correctness bugs, spec/documentation drift, and technical debt. These issues block all further development — integration tests fail to compile, core features like `forceRedownload` and scope filtering are non-functional, and correctness holes (swallowed CancellationException, partial views with matching depHash) leave the system in an unreliable state. Review Round 3 must be fully resolved before any subsequent roadmap phases can proceed.

## What Changes

- Fix critical compilation blocker: remove `cacheService` parameter from `SourcesViewService` constructor invocations in 4 integration test call sites
- Fix 5 logic/correctness bugs: `forceRedownload = true` silently ignored; `REDOWNLOAD_SOURCES` mode incorrectly evicts analysis cache; `check()` ignores scope filtering; failed downloads produce partial views with matching `depHash`; `CancellationException` swallowed in broad catch
- Update 10 spec/design documents to align with actual implementation — correct `casKey` format, `sync()` signature, scope matching docs, error-handling scenarios, lifecycle diagrams
- Address 26 tech debt items (duplicate `findManagedFiles` calls, unbounded mutex registry, missing `runBlocking` guards, subprocess timeouts, vendored MCP SDK files, error messages exposing absolute paths, missing concurrency/deserialization tests, etc.)
- Add 14 proposed invariants (#18-#32) to `AGENTS.md`
- Defer 1 item (God Object extraction of `SourcesViewService`) for a future change

## Capabilities

### New Capabilities

- `fix-critical-compilation`: Fix integration test compilation failure caused by `cacheService` parameter removal from `SourcesViewService` constructor, unblocking CI pipeline
- `fix-production-logic`: Resolve 5 logic/correctness bugs: forceRedownload regression, REDOWNLOAD_SOURCES eviction bug, scope filtering in check(), partial views with matching depHash, swallowed CancellationException
- `update-specs-docs`: Update 10 spec and design documents to match actual implementation
- `fix-tech-debt`: Address 26 technical debt items across performance, concurrency, security, testing, and code quality
- `add-invariants`: Add 14 proposed invariants (#18-#32) to AGENTS.md

### Modified Capabilities

- (No existing spec requirements are changing — this is a bugfix and tech debt change, not a capability-level behavior change)

## Impact

- **Source files**: Primarily `SourcesViewService.kt`, `DependencySourcesDownloader.kt`, `SourcesMcpServer.kt`, `ViewCleanupService.kt`, `FileLockManager.kt`, `NormalizationService.kt`, and multiple test files
- **Spec/Design files**: `openspec/changes/view-directory-management/specs/*.md`, `openspec/changes/view-directory-management/design.md`, `docs/design/view-lifecycle-management.md`
- **Configuration**: `AGENTS.md` (14 new invariants)
- **Build**: Fixes compilation of integration tests; eliminates vendored SDK files