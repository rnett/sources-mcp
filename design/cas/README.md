# cas

Where downloaded sources live. Each dependency is fetched once and shared by every view of every project on the machine, and disk is reclaimed when nothing refers to an entry any more. The agent never sees it directly. The developer sees it as the size of the working directory.

## What it does

- **Download and key.** ORT downloads each dependency's source: a sources artifact where one exists, otherwise its VCS repository at the resolved revision. The entry's key is the artifact hash, else the VCS identity, else the package URL, sanitized to `[A-Za-z0-9_-]`. The raw entry is kept, and its normalized form sits beside it (see [normalization](../normalization/README.md)).
- **Atomic writes.** Every entry is written to a temp directory and moved into place in one step, so a crash leaves no half-written entry. Once committed, an entry never changes. `redownload` replaces it explicitly.
- **Locks.** Concurrent syncs, including from other server processes sharing the working directory, coordinate through per-key file locks.
- **Garbage collection.** It runs inside the 60-minute cleanup loop.
  - It deletes raw and normalized entries that no view manifest references and that are older than `SOURCES_CAS_GC_MIN_AGE_HOURS` (default 24, range 1–8760). It also deletes orphaned temp directories.
  - It deletes at most 200 entries per cycle.
  - `SOURCES_CAS_GC_ENABLED=false` turns it off for that process.
  - GC and sync share a barrier lock. Sync holds it while it touches the CAS, and GC tries once without waiting, then skips the cycle. A manifest GC can't read safely aborts the whole cycle, deleting nothing.

## Not this

- No pruning of stale lock files or of the analyzer cache.
- No separate retention for raw and normalized entries.

## Where it's heading

- Possibly narrowing the GC barrier, if sync and GC contention shows up in use.
