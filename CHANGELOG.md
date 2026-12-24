# Changelog

All notable changes to MultiForge are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.10.0] - 2026-12-24

- Removed the SoA entity physics and batch distance kernels (Java, Panama and C) and the benchmark that only measured them: nothing in the mod called them.

### Changed
- 1.16.5: `regionParallelEntities` is now `false` by default and marked experimental. Existing `multiforge.toml` files keep their value.
- 1.16.5: entities are only deferred to the parallel pass after a tick that had at least `entityParallelThreshold` of them.
- 1.16.5: regions are split only by where the entities are, no longer by tick time.

### Fixed
- 1.16.5: chunk tasks are no longer run while entity workers are ticking, unless a worker stalls for 20 ms.
- 1.16.5: a crowded region is split even when other regions also hold entities.
- `deploy/rcon.py` returns long replies in full.

### Removed
- `benchmarks/MultiForgeCompleteBench.java`, which called native functions that do not exist.

## [1.9.1] - 2026-12-22

### Fixed
- 1.16.5: `/multiforge reload` now applies `computeWorkerThreads` and `maxRegions` to the worker pools. They only took effect after a restart.

## [1.9.0] - 2026-12-22

### Fixed
- 1.16.5 explosions now destroy the same blocks as vanilla. They used a separate random generator, so craters and the world's random sequence differed.
- 1.16.5 explosions near unloaded chunks no longer treat them as empty; vanilla handles those.
- 1.16.5 entity distance in explosions now rounds like vanilla.

### Changed
- The 1.16.5 mixin replaces only the block raymarch and the exposure lookups. Damage and knockback run as vanilla code, so other mods that hook them keep working.

### Testing
- The mixin audit now compares blocks, random draws and entity exposure with vanilla on an in-memory world. 1.16.5 has still not been tested on a live server.

## [1.8.1] - 2026-12-22

### Fixed
- Pending chunk tasks could run while explosion workers were reading blocks, so 1.18+ explosions occasionally differed from vanilla.

## [1.8.0] - 2026-12-22

### Added
- **1.18.2, 1.20.1, 1.21.1:** `/multiforge bench [radius]` times the explosion block calculation on one thread and on the workers, at your position, without destroying anything.
- **1.18.2, 1.20.1, 1.21.1:** `/multiforge config` shows the settings in effect.

## [1.7.0] - 2026-12-22

### Added
- 1.18.2, 1.20.1 and 1.21.1: entity exposure to explosions is computed on workers, with damage and knockback identical to vanilla.
- Settings `parallelExposure` and `minExposureEntities` (add them by hand to an existing `multiforge.properties`).

## [1.6.0] - 2026-12-22

### Added
- NeoForge 1.21.1 build with parallel explosion raymarching and the vanilla parity test.

## [1.5.1] - 2026-12-22

### Fixed
- 1.18.2 and 1.20.1 ran vanilla's explosion raymarch in addition to the parallel one, making explosions slower than without the mod. Blocks destroyed were correct.

## [1.5.0] - 2026-12-22

### Added
- Forge 1.18.2 build with parallel explosion raymarching and the vanilla parity test.

## [1.4.0] - 2026-12-22

### Added
- Forge 1.20.1 build with parallel explosion raymarching, identical in result to vanilla.
- In-world GameTest comparing the two, run in CI.

## [1.3.0] - 2026-12-22

### Added
- `/multiforge config`, `enable`, `disable` and `reset`.
- `/multiforge status` shows the parallel share of entity ticks and mean parallel explosion time.

## [1.2.0] - 2026-12-22

### Fixed
- A crowd of entities inside a single region never ran in parallel.
- Workers kept ticking after the circuit breaker returned control to the server thread.
- One throwing entity skipped the rest of its region for that tick.
- `maxRegions` could be exceeded when several regions were hot at once.

### Changed
- Each dimension has its own region tree, released when the world unloads.
- `/multiforge regions` lists regions per dimension.

## [1.1.0] - 2026-12-22

### Added
- Java 8 support, the usual runtime for 1.16.5 servers. Earlier builds failed to start on it.
- Mixin audit test that applies every mixin through Forge's class loader without accepting the EULA.
- CI runs the tests on Java 8 and Java 21.

## [1.0.1] - 2026-12-22

### Fixed
- Region and compute pools never ran more than 4 threads, whatever the core count.
- An existing `config/multiforge.toml` was rewritten on every start (comments lost; reset to defaults if unreadable).
- `entityDenylist` was ignored for primed TNT.
- Vehicles and passengers could be ticked on worker threads.
- A failed explosion slice silently truncated the blast; a late error could apply an explosion twice.
- `JavaParallelBackend` could overcount destroyed blocks.
- Split/merge thresholds that would make regions oscillate are now corrected.

### Removed
- Config keys that had no effect: `memoryWorkerThreads`, `terrainGenThreads`, `targetTickBudgetMs`, `gpuEnabled`.

### Changed
- Documentation now states that the native AVX2 backend is only used by `/multiforge bench`.

## [1.0.0] - 2026-12-14

### Added
- Drop-in, server-only Forge `1.16.5` mod (`IGNORESERVERONLY`) — no Forge server jar patching required.
- Multi-Release JAR packaging with Java 11+ fallback (`Java-Parallel-CPU`) and Java 21 Panama FFM native backend (`Panama-CPU-AVX2`) using embedded `natives/linux-x86_64/libmultiforge_native.so` (AVX2 + OpenMP).
- `AdaptiveRegionTree` with dynamic split/merge and 1-chunk safety moat separating parallel regions.
- `AdaptiveTickExecutor` with `ServerChunkProvider` task pumping, worker exception isolation, and configurable `regionTimeoutMs` circuit breaker (`5000 ms` default).
- Parallel explosion raymarching and entity exposure checks (`ExplosionMixin`).
- Lock-free chunk fast-path (`ServerChunkProviderMixin`, priority `500`) compatible with ModernFix `5.13.0` (`bailIfServerDead`).
- Background worker thread pool uncapping (`UtilMixin` via `@ModifyArg` on `MathHelper.clamp`, composable with ModernFix).
- Runtime TOML configuration (`config/multiforge.toml`) and admin commands (`/multiforge status`, `regions`, `reload`, `bench 256`).
- Reproducible build bootstrap (`scripts/bootstrap_forge.sh`), GitHub Actions CI workflow, unit tests, and benchmark/stress suites.
