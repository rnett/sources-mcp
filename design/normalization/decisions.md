# normalization decisions

- **A mandatory pipeline of composable steps** (2026-07-28). Normalization is a fixed, ordered list of steps run by one pipeline. Each step can roll back on failure. Gains: each rule lives in one step, and the order is visible in one place.
- **Two-stage commit** (2026-07-28). The raw download is committed to the CAS first, then normalized into `norm-v1-<rawCasKey>`, and the downloader returns only the normalized path. Gains: the raw source survives, so a rule change re-normalizes without re-downloading. Rejected: normalizing before commit (it destroys the raw source).
- **Blacklist, not allowlist** (2026-07-28). Pruning removes known noise and keeps everything else. Gains: unusual source types survive. Costs: new kinds of noise get through until they're added.
- **Ecosystem priority JVM > NPM > Python > Cargo > Go** (2026-07-28). When manifests for several ecosystems are present, the first in this order decides ecosystem-specific rules.
- **Hoist JVM source roots** (2026-07-28). VCS JVM sources are hoisted to match a sources jar's layout. Non-hoisted `src/` content is kept, and `.jar` files are pruned. Gains: the same library looks the same whether it came from a jar or from git.
- **`normalize()` is blocking** (2026-07-28). Normalization is a plain blocking function, called off the coroutine pool, with no `runBlocking` inside.
