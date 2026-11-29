# tool-provisioning decisions

Nothing is built yet. These decisions were made when it was designed, and they still stand.

- **Lazy provisioning into the CAS** (2026-08-07). All five helper tools would be fetched on first use into `cas/tools/<tool>/<version>/<os-arch>`, from allowlisted hosts, with SHA-256 verification. GC would keep the newest N versions. Gains: the jar stays the same size, and only tools a project needs are fetched. Costs: a first-use download and network dependency. Rejected: bundling all toolchains (about 400 MB); a hybrid that bundles `python-inspector` only (two code paths).
- **No global `PATH` mutation and no ORT fork** (2026-08-08). Provisioned tools reach ORT only through a per-call seam that ORT provides. Until it exists the feature is blocked (upstream issue ort#12279). Gains: no cross-call interference, and no fork to maintain. Costs: the feature waits on upstream.
