# KMP-Owned In-Process Resumable ModelPack Transfers

We keep `ModelPack` downloads in-process on both Android and iOS, driven by a single deep `ModelPack` module in KMP `shared` above a narrow OS transport seam (`ModelPackTransferPort`), rather than delegating transfer orchestration to OS background daemons (`WorkManager` / `URLSessionConfiguration.background`).

## Considered Options

- **OS-managed background daemons (`WorkManager` on Android + `URLSessionConfiguration.background` on iOS)**: Continues downloading when the app is suspended or killed, but splits HTTP Range/206/416 handling, redirect preservation, concurrency tokens, speed/ETA smoothing, checksum verification, and active-core promotion into two divergent native state machines outside KMP `shared`.
- **In-process native downloaders calling back up into `WordwayViewModel` (status quo)**: Avoids OS daemon lock-in, but duplicates ~1,100 lines of Range/retry/reconciliation policy across Android and iOS and causes 350ms progress callbacks to trigger full UI state reloads from SQLite.

## Consequences

- KMP `shared` owns 100% of `ModelPack` transfer state transitions, HTTP Range resume (`200`/`206`/`416`), EMA speed/ETA calculation, startup disk reconciliation, and post-install `DeviceTier` benchmark calibration behind one testable interface.
- Android (`HttpURLConnection` / file I/O) and iOS (`URLSession` + redirect delegate / file I/O) implement only a thin byte-streaming, atomic move, and SHA-256 adapter behind `ModelPackTransferPort`.
- High-frequency download progress ticks stay in memory on the `ModelPacks` `StateFlow`, while SQLite records only durable lifecycle transitions and coarse resume checkpoints (~2 MB or on pause/error).
- Learners pause/resume transfers explicitly across foreground sessions; if background downloads while terminated become a retention requirement post-beta, a dedicated background-daemon adapter can sit behind a revised seam without re-duplicating catalog or reconciliation policy.
