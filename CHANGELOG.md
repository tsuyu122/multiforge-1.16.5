# Changelog

All notable changes to MultiForge 1.16.5 are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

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
