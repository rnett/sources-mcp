# ort-config stories

## Leaving out the test fixtures

A monorepo has a `samples/` directory with dozens of throwaway projects, and their dependencies flood the view. The developer adds an `excludes` path for `samples/**` to `.ort.yml` at the project root. The agent calls `sync_dependencies` with `fresh`, and the view no longer has them.

## Why isn't my config working?

The developer has an `~/.ort/config.yaml` and a `.ort.yml`, and the view still includes what they excluded. The agent calls `show_active_config`. It shows that the repo file failed to parse, with a warning code, and that defaults were used. The developer fixes the YAML indentation, and the next sync honours it.
