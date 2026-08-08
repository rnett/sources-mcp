# Tasks: Dependency analysis foundations — options and configuration plumbing

> Sequencing: this change is the UNBLOCKED root prerequisite for `build-provenance-supplement` (Phase 1) and for `self-contained-tool-provisioning`; both declare `depends_on: [dependency-analysis-foundations]`. It owns dependency-analysis plumbing that is already landed in committed production code — these tasks are spec-ownership/sync tasks (no code), since implementation is complete.

## 1. Dependency Analysis Options (spec ownership)

- [ ] 1.1 Spec-sync the Dependency Analysis Options requirement to the main `dependency-analysis` spec: the `DependencyRequestOptions` data class (fields and defaults) threaded through `DependencyAnalyzer.analyzeDependencies` and `SourcesViewService.sync` (`DependencyRequestOptions.kt:6-10`, `DependencyAnalyzer.kt:77-81`, `SourcesViewService.kt:81`). Owner task — no code, the plumbing is landed.

## 2. Shared Config & Secure Setup.py Analysis (spec ownership)

- [ ] 2.1 Spec-sync the Single Shared Repository/Analyzer Configuration requirement (single `RepositoryConfiguration` derived once and shared between `findManagedFiles` and `analyze`, Invariant #29; `DependencyAnalyzer.kt:105-113,206-213`) and the Secure-by-Default Setup.py Analysis requirement (`analyzeSetupPyInsecurely = false` default, `SetupPyResolutionRejected` path-free gate, `withPackageManagerOption("PIP", ...)` mapping; `DependencyAnalyzer.kt:30-32,97-103,148-164`). Owner task — no code.

## 3. Spec-Signature Parity Verification

- [ ] 3.1 Verify Invariant #27 spec-signature parity between the new spec requirements and the landed code: `DependencyRequestOptions.kt:6-10`, `DependencyAnalyzer.kt:30-32,97-103,105-113,148-164,206-213`, `SourcesViewService.kt:81,97`. Confirm the spec delta's method/field signatures match the committed code exactly before syncing.
