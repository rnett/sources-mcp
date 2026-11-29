# ort-config

How the developer shapes analysis: with ORT's own config files on disk. `show_active_config` explains which of those files are in effect. Part of [dependency-analysis](../README.md).

## What it does

- **Global config.** The first of `config.yml` and `config.yaml` found under `ORT_CONFIG_DIR` (default ORT's data dir, `~/.ort`). `ort.*` environment overrides apply as in ORT.
- **Repo config.** The first of `.ort.yml`, `.ort.yaml`, `.ort/config.yml` and `.ort/config.yaml` found in the project root. Parent directories are not searched.
- **Explicit paths.** `ortConfigFile` and `ortRepoConfigFile` on the tools can point at a file explicitly. These are the only ORT-related tool parameters.
- **Loading.** ORT's own loaders read both layers, and they are merged once, with ORT's semantics. Excludes, scope filters, package-manager options and pip's insecure mode are all set this way.
- **A bad file never fails a sync.** An unreadable, oversized (over 1 MiB) or invalid file falls back to defaults with a deduplicated warning code.
- **Caching.** Loaded config is cached for 5 minutes, up to 64 entries.
- **`show_active_config`** (read-only). It reports which files were found and loaded, the warnings, and a summary of the effective analyzer config. Token, password, secret and key values are redacted.

## Not this

- No ORT settings mirrored as tool parameters. Customizing means editing a file and syncing again.
- No JSON patch for excludes/includes. It is deferred until editing files proves to be friction.

## Where it's heading

- Possibly a parent-directory walk for repo config (deferred from v1).

## Notes

- `show_active_config` builds its own config loader, so its cache is separate from the analyzer's. Nobody has checked whether the two can disagree right after an edit; that depends on the cache key.
