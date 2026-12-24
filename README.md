# MultiForge

## Supported versions

| Minecraft | Loader | Java | Parallel explosions | Parallel entity ticks |
| --- | --- | --- | --- | --- |
| 1.16.5 | Forge 36.2.39+ | 8+ | yes | yes (TNT, items, XP orbs) |
| 1.18.2 | Forge 40+ | 17 | yes | no |
| 1.20.1 | Forge 47+ | 17 | yes | no |
| 1.21.1 | NeoForge 21.1+ | 21 | yes | no |

The 1.18+ builds parallelize two parts of explosions: the block raymarch and, from 16 entities up, how exposed each entity is to the blast. The raymarch alone is a modest gain: on a 12-thread desktop the block calculation of a radius 4 (TNT) explosion went from about 0.48 ms to 0.36 ms on 1.18.2. Modern Minecraft keeps entities in one global structure, so ticking them from several threads risks corrupting the world. Their settings live in `config/multiforge.properties`, and `/multiforge` offers `status`, `enable`, `disable`, `reset` and `reload`. Source: [`versions/`](versions/).

The rest of this page describes the **1.16.5** build.

Server-only Forge 1.16.5 mod for multicore scaling. Drop the JAR in `mods/` — clients don't need it (`IGNORESERVERONLY`), and it doesn't patch the Forge server jar.

Download: [Releases](https://github.com/tsuyu122/multiforge-1.16.5/releases/latest) · License: [MIT](LICENSE)

## Benchmarks

These numbers are from **v1.0.0** and have not been re-measured since. The first row is a synthetic command, not gameplay.

Measured on a Xeon E5-2699 v3 (36T, AVX2), Linux x86_64, Forge `1.16.5-36.2.39`, `-Xms1G -Xmx3G`.

![Overworld MSPT comparison between Stock Forge 1.16.5 and MultiForge v1.0.0](docs/assets/bench-tnt-mspt.svg)

![256-TNT raymarch speedup and Java 17 modpack stress test](docs/assets/bench-raymarch-speedup.svg)

| Scenario | Stock Forge | MultiForge v1.0.0 |
| --- | --- | --- |
| 256-TNT synthetic raymarch (`/multiforge bench 256`, not in-game) | `83.65 ms` (1T, 1134 hits) | `9.82 ms` (36T AVX2, 1134 hits) |
| ChunkGen 16x16 (256 chunks) | `9.207 s` | `8.803 s` |
| 512-TNT chain | `30.293 ms` / `20.000 TPS` | `17.464 ms` / `20.000 TPS` |
| 1024-TNT chain | `51.614 ms` / `19.375 TPS` / `7.43 s` | `41.533 ms` / `20.000 TPS` / `6.10 s` |
| 700-entity mix (480 items, 160 arrows, 60 villagers) | `12.815 ms` / `20.000 TPS` | `11.849 ms` / `20.000 TPS` |

End-of-suite counters (Java 21 A/B): `ParallelEntities=211595`, `ParallelExplosions=1536`, `ChunkFastPathHits=46037437`, `WorkerErrors=0`, `TimeoutTrips=0`.

Also tested for 96s on Temurin Java 17 with 8 mods (`MultiForge`, `ModernFix 5.13.0`, `FerriteCore 2.1.1`, `WorldEdit 7.2.5`, `Simple Voice Chat 2.6.27`, `Clumps 6.0.0.28`, `Junior's Troll TNT 1.2.1`, `ThrowableExplosives 1.1.0`) under 100 villagers, 50 sheep, 400 items, and 512 TNTs: `20.00 TPS`, `3.90/4.00/3.97 ms` MSPT (`P95=4.46 ms`, `P99=5.42 ms`), zero Mixin/CME/Watchdog errors, clean exit.

## What it does

- **Spatial regions (`AdaptiveRegionTree`, `AdaptiveTickExecutor`):** gives each dimension its own dynamic regions (`4` up to `max(4, cores / 2)`), split by where the entities are, with a 1-chunk moat so neighboring workers don't touch the same `ChunkHolder`. Parallelizes safe entity ticks (`TNTEntity` with `fuse > 2`, `ItemEntity`, `ExperienceOrbEntity`) once `entityParallelThreshold` (`64`) is reached. **Experimental and off by default** since these entities can still change the world from a worker thread (pressure plates, tripwires, portals); enable it with `regionParallelEntities = true`.
- **Parallel explosions (`ExplosionMixin`):** splits `16x16x16` explosion raymarching across worker threads, in Java, on every platform, with the same blocks and random draws as vanilla. Near unloaded chunks vanilla runs instead. The embedded C/OpenMP AVX2 library (`PanamaCpuBackend`, Linux x86_64 + Java 21) is currently used only by `/multiforge bench`, not by in-game explosions.
- **Chunk fast-path (`ServerChunkProviderMixin`):** runs at priority `500` (before ModernFix's `bailIfServerDead`) so workers read loaded chunks lock-free instead of blocking on `CompletableFuture.join()`.
- **Background threads (`UtilMixin`):** removes vanilla's 7-thread cap on `Util.makeExecutor` via `@ModifyArg` on `MathHelper.clamp` (`require = 0`), avoiding the `@ModifyConstant` conflict with ModernFix.
- **Watchdog safety:** pumps `ServerChunkProvider` tasks while workers run and trips a circuit breaker after `regionTimeoutMs` (`5000 ms` default).

## Install

Put `multiforge-1.16.5-1.9.1.jar` into your Forge `1.16.5` (`36.2.39+`) server's `mods/` folder.

**Java 8:** no extra flags.
```bash
java -Xms4G -Xmx8G -XX:+UseG1GC -jar forge-1.16.5-36.2.39.jar nogui
```

**Java 11 / 17 (G1GC, `Java-Parallel-CPU`):**
```bash
java -Xms4G -Xmx8G -XX:+UseG1GC \
  --add-opens=java.base/java.lang=ALL-UNNAMED \
  --add-opens=java.base/java.util=ALL-UNNAMED \
  --add-opens=java.base/java.util.jar=ALL-UNNAMED \
  --add-opens=java.base/java.util.concurrent=ALL-UNNAMED \
  --add-opens=java.base/java.security=ALL-UNNAMED \
  --add-opens=java.base/java.lang.invoke=ALL-UNNAMED \
  --add-opens=java.base/java.nio=ALL-UNNAMED \
  --add-opens=java.base/java.io=ALL-UNNAMED \
  --add-opens=java.base/java.net=ALL-UNNAMED \
  --add-opens=java.base/sun.nio.ch=ALL-UNNAMED \
  --add-opens=java.base/java.lang.reflect=ALL-UNNAMED \
  --add-exports=java.base/sun.security.util=ALL-UNNAMED \
  -jar forge-1.16.5-36.2.39.jar nogui
```

**Java 21 on Linux x86_64 (ZGC; the native AVX2 library loads too, but only `/multiforge bench` uses it):** add `-XX:+UseZGC -XX:+ZGenerational --enable-preview --enable-native-access=ALL-UNNAMED` (replacing `-XX:+UseG1GC`).

**Pterodactyl:** import [`deploy/pterodactyl/egg-multiforge-1.16.5.json`](deploy/pterodactyl/egg-multiforge-1.16.5.json) or follow [`deploy/pterodactyl/README.md`](deploy/pterodactyl/README.md).

## Config & commands

Config is generated at `config/multiforge.toml`:

```toml
[general]
enabled = true

[explosions]
parallelExplosions = true
parallelExplosionExposure = true

[entities]
regionParallelEntities = false
entityParallelThreshold = 64
parallelMobTicking = false
entityDenylist = "minecraft:player,minecraft:villager,minecraft:wandering_trader"

[chunks]
chunkFastPath = true

[threading]
unlockBackgroundThreads = true
backgroundThreads = 0
computeWorkerThreads = 0
regionTimeoutMs = 5000

[regions]
initialRegions = 4
maxRegions = 0
minRegionChunkSpan = 4
splitMsptThreshold = 32.0
mergeMsptThreshold = 12.0
hysteresisTicks = 100

[native]
nativeBackendEnabled = true
```

Commands:
- `/multiforge status` — backend, TPS, MSPT (`1s/5s/60s`, P95, P99), counters
- `/multiforge regions` — spatial region bounds, tick time, entity counts
- `/multiforge reload` — reload `config/multiforge.toml` (thread counts need a restart)
- `/multiforge config` — settings currently in effect
- `/multiforge enable` / `disable` — turn parallel work on or off until restart
- `/multiforge reset` — clear metrics before measuring
- `/multiforge bench 256` — 1-thread vs parallel explosion raymarch parity check

## Notes

- On Java 21, Mixin `0.8.4` / ASM `9.0` (bundled with Forge 1.16.5) logs `Error loading class: java/lang/AutoCloseable` (class version 65). It's harmless on Java 21 and doesn't show up on Java 11/17.
- The native `.so` is Linux x86_64 only; other platforms fall back to `Java-Parallel-CPU` automatically.
- Players, villagers, and wandering traders stay on the main thread by default (`entityDenylist`).
- Benchmarks above were driven via RCON (entities/chunks/explosions), without real players connected.

## Build

Requires Linux x86_64, `gcc` with OpenMP, JDK 21, and `curl`. No Mojang or Forge binaries are stored in this repo.

```bash
bash scripts/bootstrap_forge.sh   # downloads Forge 1.16.5-36.2.39 libs to .forge-cache/
bash build.sh                     # builds native .so + dist/multiforge-1.16.5-<VERSION>.jar
bash tests/run_unit_tests.sh      # tests both Java and Panama AVX2 backends
```

Layout: `src/main/java` (Java 8+), `src/main/java21` (Panama FFM), `native/` (C/OpenMP), `scripts/` (bootstrap), `tests/` (unit, A/B, modpack stress), `benchmarks/`, `deploy/` (`systemd` template + `rcon.py`).

See [CHANGELOG.md](CHANGELOG.md), [CONTRIBUTING.md](CONTRIBUTING.md), and [SECURITY.md](SECURITY.md).
