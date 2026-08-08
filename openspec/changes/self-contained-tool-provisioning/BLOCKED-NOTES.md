# BLOCKED — Implementation Notes (for when unblocked)

> This change is **BLOCKED** pending upstream ORT support (see `.openspec.yaml` and
> `roadmap.md`). The blocking marker and tracked issue live in `.openspec.yaml`
> (`status: blocked`, `https://github.com/oss-review-toolkit/ort/issues/12279`).
> These notes preserve the research-design knowledge that previously lived in
> `reports/research_bundling_no_tiers.md` and `reports/research_bundling_other_ecosystems.md`,
> so nothing is lost now that `reports/` is removed. Full detailed design is in
> `design.md`; this file records the dense research highlights that must survive.

## Design intent (summary)

Provision the five small ORT helper binaries lazily into the CAS on first use through a
single `ToolProvisioner` + `ToolCatalog`; **nothing is bundled** into the shadowJar
(Vendor-Free Workspace, Invariant #31; shadowJar delta +0MB). Layout:
`cas/tools/<tool>/<version>/<os-arch>`. Resolution order: CAS hit → PATH probe → file-lock
→ allowlisted download → SHA256 verify → atomic move. The design superseded an earlier
hybrid that bundled only the small `python-inspector` wheel (~+0.1MB); the user decision
made all five tools fully lazy.

The five tools (all external to the JVM, not guaranteed on host):
1. `python-inspector` (Pip) — pinned 0.15.2, satisfies ORT `[0.9.2,)`, py3-none-any wheel (~103KB, Apache-2.0), Python 3.x runtime required.
2. `nuget-inspector` (NuGet) — v0.10.0, 5 assets (linux-arm64 36.5MB, linux-x64 39.1MB, osx-arm64 36.5MB, osx-x64 38.7MB, win-x64 40.2MB), Apache-2.0 AND MIT, self-contained .NET.
3. `mix_sbom` (Mix) — v0.10.0, Burrito per-OS (Linux ARM64 15.6 / Linux X64 16.1 / macOS ARM64 10.0 / macOS X64 10.0 / Windows X64 22.0 MB), BSD-3-Clause, self-contained Erlang.
4. `bombom` (Rebar3) — v1.1.1, **Linux-only** (amd64 57.8 / arm64 56.9 MB), Apache-2.0, self-contained OTP + rebar3 (musl).
5. `buildozer` (Bazel, buildtools v8.5.1) — 8 OS/arch static binaries, 7.0–7.7MB, Apache-2.0, Go static; provision lazily only when MODULE.bazel overrides are analyzed.

## Release-asset verification approach

Assets verified via the **GitHub release API** (aboutcode-org/nuget-inspector,
erlef/mix_sbom, erlef/bombom, bazelbuild/buildtools) and pypi.org/files.pythonhosted.org
for the python-inspector wheel. At implementation time, re-verify each asset's exact
per-version name and SHA256 via the API, since asset naming can change between releases;
pin them per-version in the `ToolCatalog`.

## ~29-PM matrix highlights (ORT 92.0.0)

ORT 92 enables 30 default PackageManagers; `DependencyAnalyzer.supportedPackageManagers()`
filters `Unmanaged`, leaving **29 active**. Only 6 are pure-JVM/no-binary and need nothing:
GradleInspector (Tooling API daemon, no `gradle` CLI), Maven/Tycho (Plexus JVM), Bundler
(embedded JRuby), Carthage (parser), SpdxDocumentFile, OrtProjectFile (parser). The other 23
shell out. Of those 23, only the five tools above are small, independently-distributed helper
binaries worth lazy-provisioning. All other helper-backed PMs (NPM/Yarn/Yarn2/PNPM, GoMod,
Cargo, Bower, CocoaPods, Composer, Conan, Gleam, Pub, SBT, Stack, SwiftPM) remain documented
`setup-*` prerequisites — too large or too platform-specific to provision and NOT part of this
program. `Poetry`/`Pipenv` delegate to `python-inspector` and are covered by its provisioning
(their CLI binaries remain documented prereqs). Full 9-column matrix and call sites were in
the removed report (ORT source: `PythonInspector.kt:47-50`, `NuGetInspector.kt:39`,
`MixSbomCommand.kt:27`, `BombomCommand.kt:27`, `Bazel.kt:142-146,290-356`).

## Hard constraints

- **No global PATH mutation**: ORT locates helpers exclusively through the process
  environment; augment only the per-analysis-call `PATH` env map handed to ORT's
  `PackageManager`/`ProcessCapture` (`design.md` §Analyzer Integration Point). Never mutate
  the global `PATH` / `ProcessEnvironment`.
- **Vendor-free workspace** (Invariant #31): nothing bundled into the shadowJar; downloads to CAS at runtime.
- **No ORT fork**: do not modify ORT; rely on its version-check (`getVersionRequirement`),
  `PATH` lookup, `python-inspector` double-run, and `requireSuccess`.

## Open evidence gaps (verify at implementation time)

- Exact license SPDX: nuget-inspector `Apache-2.0 AND MIT`; mix_sbom BSD-3-Clause; bombom Apache-2.0; python-inspector Apache-2.0.
- buildozer asset naming may change between buildtools releases — pin per-version asset names/hashes in the catalog at implementation time.
- python-inspector pinned 0.15.2 + its PyPI wheel SHA256 must be verified at implementation time; must stay inside ORT's `[0.9.2,)` window.
- No end-to-end provisioning test on a minimal image without any helper preinstalled was run in the research phase.
