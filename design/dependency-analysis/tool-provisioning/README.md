# tool-provisioning

Nothing here is built yet. Part of [dependency-analysis](../README.md).

## What it does

Nothing yet. `DevScopePatterns.kt` (the dev-scope pattern table) and the GC step that prunes old `cas/tools` versions were landed early as foundations. Nothing calls either.

## Where it's heading

An agent should be able to analyze Python, NuGet, Mix and Bazel projects without the developer installing ORT's helper tools first. The helpers are `python-inspector`, `nuget-inspector`, `mix_sbom`, `bombom` and `buildozer`.

The server would fetch each one lazily, the first time it's needed, into the CAS (`cas/tools/<tool>/<version>/<os-arch>`). It would fetch only from allowlisted hosts and verify each against a pinned SHA-256. ORT would find them through a per-call tool path. Nothing would be bundled in the jar.

This is blocked upstream, and the firmness is "high priority, once unblocked". ORT has no way to give one analysis its own tool path. Changing the process-wide `PATH` is off the table, and so is forking ORT. The request is [oss-review-toolkit/ort#12279](https://github.com/oss-review-toolkit/ort/issues/12279), opened on 2026-08-08. On 2026-11-29 it was open. The maintainer favoured adding an `environment` parameter to `findManagedFiles()` but worried about threading it deep. No PR exists.

Still open beyond the blocker: each tool's exact release asset names and hashes, and an end-to-end provisioning test on a minimal image. `bombom` is Linux-only.

## Not this

- No bundling of helper tools in the jar. All of them would add about 400 MB.
