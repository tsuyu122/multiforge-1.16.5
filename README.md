# MultiForge 1.16.5 (`v1.0.0`)

**MultiForge** is a drop-in, server-only Forge `1.16.5` performance and multicore scaling mod. Clients do **not** need the mod installed (`IGNORESERVERONLY`), no Forge server jar patching is required, and this repository contains **zero** Minecraft/Forge proprietary binaries or decompiled vanilla sources.

> Download the prebuilt JAR from the **[GitHub Releases](https://github.com/tsuyu122/multiforge-1.16.5/releases/latest)** page.

---

## Key Capabilities

- **Adaptive Spatial Region Multithreading (`AdaptiveRegionTree` & `AdaptiveTickExecutor`):** Partitions active dimensions into dynamically balancing spatial regions (4 up to `max(4, cores / 2)`) with a 1-chunk boundary moat so adjacent regions never race on shared `ChunkHolder` state. Safe high-volume entities (`TNTEntity` countdown ticks with `fuse > 2`, `ItemEntity`, `ExperienceOrbEntity`) execute in parallel once `entityParallelThreshold` (`64`) is met.
- **Parallel Explosion Raymarching & Native AVX2/OpenMP Acceleration:** Parallelizes `16x16x16` explosion raycasting across worker threads (`ExplosionMixin`), offloading batch raymarching to an embedded Linux `x86_64` AVX2/OpenMP native library (`natives/linux-x86_64/libmultiforge_native.so`) via Java 21 Panama FFM (`Panama-CPU-AVX2`), with automatic fallback to `Java-Parallel-CPU` on Java 11, Java 17, Windows, or ARM64.
- **Lock-Free Worker Chunk Fast-Path (`ServerChunkProviderMixin`):** Executes with priority `500` ahead of other chunk mixins (including ModernFix `bailIfServerDead`) so worker threads read already-loaded chunks lock-free without main-thread `CompletableFuture.join()` deadlocks.
- **Unlocked Background Thread Pool (`UtilMixin`):** Removes vanilla's 7-thread cap on `Util.makeExecutor` via `@ModifyArg` on `MathHelper.clamp` (`require = 0`), composing cleanly alongside ModernFix `useHigherThreadCount`.
- **Circuit Breaker & Exception Isolation:** Pumps `ServerChunkProvider` tasks while workers run and enforces a configurable `regionTimeoutMs = 5000` circuit breaker to prevent `ServerHangWatchdog` hangs.

---

## Architecture

```mermaid
flowchart LR
    MC["Forge 1.16.5 Server"] --> M["Thin Mixins (Explosion, ServerWorld, ServerChunkProvider, Util, World)"]
    M --> H["MultiForgeHooks"]
    H --> E["MultiForgeEngine"]
    E --> R["AdaptiveRegionTree (1-chunk safety moat)"]
    E --> T["AdaptiveTickExecutor (pump + circuit breaker)"]
    E --> B["ComputeBackend"]
    B --> J["Java-Parallel-CPU (Java 11/17+, Windows/ARM64)"]
    B --> P["Panama-CPU-AVX2 (Java 21 Linux x86_64 + OpenMP)"]
```

---

## Repository Structure

| Path | Description |
| --- | --- |
| `src/main/java/` | Java 11+ mod source (`core`, `forge`, ultra-thin `mixin` entrypoints) |
| `src/main/java21/` | Java 21 Multi-Release `PanamaCpuBackend` (`META-INF/versions/21/`) |
| `src/main/resources/` | `META-INF/mods.toml`, `multiforge.mixins.json`, `pack.mcmeta` |
| `native/` | C/OpenMP AVX2 native kernel (`multiforge_native.c`) |
| `scripts/` | `bootstrap_forge.sh` to fetch Forge `1.16.5-36.2.39` libraries locally |
| `tests/` | Unit tests (`MultiForgeUnitTest.java`) and parameterized stress/A-B runners |
| `benchmarks/` | Standalone micro-benchmarks and TNT Wars benchmark helper |
| `deploy/` | Generic `systemd` template (`multiforge.service`) and CLI `rcon.py` utility |
| `VERSION` | Single source of truth for the mod version |

---

## Installation

1. Download `multiforge-1.16.5-1.0.0.jar` from [Releases](https://github.com/tsuyu122/multiforge-1.16.5/releases/latest) (or build it from source below).
2. Place it in your Forge `1.16.5` (`36.2.39+`) server's `mods/` folder.
3. Start the server using your preferred Java version:

### Java 11 or Java 17 (Standard Modpacks — `Java-Parallel-CPU`)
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

### Java 21 Linux `x86_64` (Maximum Performance — `Panama-CPU-AVX2` + Generational ZGC)
Add `--enable-preview --enable-native-access=ALL-UNNAMED` to activate the embedded AVX2/OpenMP backend:
```bash
java -Xms4G -Xmx8G -XX:+UseZGC -XX:+ZGenerational \
  --enable-preview --enable-native-access=ALL-UNNAMED \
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

---

## Verified Benchmarks

Tested on dedicated hardware: **Intel Xeon E5-2699 v3 (36 threads, AVX2)**, Linux `x86_64`, Forge `1.16.5-36.2.39`, `-Xms1G -Xmx3G`.

### 1. Java 21 A/B Comparison (`tests/ab_bench.py`, OpenJDK `21.0.13`, `Panama-CPU-AVX2`)

| Scenario | Stock Forge 1.16.5 | MultiForge v1.0.0 | Result |
| --- | --- | --- | --- |
| **Micro-bench: 256 TNTs Raymarch** (`/multiforge bench 256`) | `83.65 ms` (1-Thread, 1134 hits) | `9.82 ms` (`Panama-CPU-AVX2` 36T, 1134 hits) | **`8.52x` speedup** (100% parity) |
| **16x16 ChunkGen (256 chunks)** | `9.207 s` | `8.803 s` | **-4.4%** wall time |
| **512-TNT Chain** (Overworld MSPT / TPS) | `30.293 ms` / `20.000 TPS` | `17.464 ms` / `20.000 TPS` | **-42.3% MSPT** |
| **1024-TNT Chain** (Overworld MSPT / TPS / Detonation) | `51.614 ms` / **`19.375 TPS`** / `7.43 s` | `41.533 ms` / **`20.000 TPS`** / `6.10 s` | **Maintains `20.000 TPS`** (-19.5% MSPT) |
| **700-Entity Mix** (480 items + 160 arrows + 60 villagers) | `12.815 ms` / `20.000 TPS` | `11.849 ms` / `20.000 TPS` | `-7.5%` MSPT |

Telemetry at end of suite: `ParallelEntities=211595 | SeqEntities=120675 | ParallelExplosions=1536 | ChunkFastPathHits=46037437 | WorkerErrors=0 | TimeoutTrips=0`.

### 2. Java 17 Real Modpack 96s Stress Test (`tests/modpack_stress.py`, Temurin `17.0.21.1`, `Java-Parallel-CPU`)

Tested together with 7 production/TNT mods (`8` mods total):
- `multiforge-1.16.5-1.0.0.jar` (`1.0.0`)
- `modernfix-forge-5.13.0+mc1.16.5.jar` (`5.13.0+mc1.16.5`)
- `ferritecore-2.1.1-forge.jar` (`2.1.1`)
- `worldedit-mod-7.2.5-dist.jar` (`7.2.5+57d5ac9`)
- `voicechat-forge-1.16.5-2.6.27.jar` (`1.16.5-2.6.27`)
- `Clumps-6.0.0.28.jar` (`6.0.0.28`)
- `Junior'sTrollTNT-v1.2.1-1.16.5.jar` (`1.2.1`)
- `ThrowableExplosives-1.16.5-1.1.0.jar` (`1.1.0`)

Workload: `100` villagers + `50` sheep + `400` dropped items + `512` TNTs across 4 spatial quadrants over 96 seconds:
- Boot time: `14.32 s` (`0` Mixin errors, `0` ASM `AutoCloseable` warnings)
- Sustained MSPT `(1s/5s/60s)`: `3.90 / 4.00 / 3.97 ms` (`P95=4.46 ms`, `P99=5.42 ms`, **`20.000 TPS`**)
- Counters: `ParallelEntities=269148 | SeqEntities=356571 | ParallelExplosions=512 | ChunkFastPathHits=21964749`
- Errors/Hangs: `WorkerErrors=0 | TimeoutTrips=0 | CME=0 | Watchdog=0 | SIGSEGV=0` (clean shutdown `exit_code=0`)

---

## Configuration (`config/multiforge.toml`)

Generated automatically on first boot:

```toml
[general]
enabled = true

[explosions]
parallelExplosions = true
parallelExplosionExposure = true

[entities]
regionParallelEntities = true
entityParallelThreshold = 64
parallelMobTicking = false
entityDenylist = "minecraft:player,minecraft:villager,minecraft:wandering_trader"

[chunks]
chunkFastPath = true

[threading]
unlockBackgroundThreads = true
backgroundThreads = 0
computeWorkerThreads = 0
memoryWorkerThreads = 0
terrainGenThreads = 0
regionTimeoutMs = 5000

[regions]
initialRegions = 4
maxRegions = 0
minRegionChunkSpan = 4
targetTickBudgetMs = 25.0
splitMsptThreshold = 32.0
mergeMsptThreshold = 12.0
hysteresisTicks = 100

[native]
nativeBackendEnabled = true
gpuEnabled = false
```

---

## Admin Commands

- `/multiforge status` — Displays active JVM/backend, TPS, MSPT (`1s/5s/60s`, `P95`, `P99`), parallel entity/explosion/fast-path counters, and error/timeout counters.
- `/multiforge regions` — Shows active spatial region bounds, tick time (`ms`), and entity counts.
- `/multiforge reload` — Reloads `config/multiforge.toml` at runtime.
- `/multiforge bench 256` — Runs an in-server single-thread vs multicore/Panama explosion parity benchmark.

---

## Known Limitations & Troubleshooting

- **`Error loading class: java/lang/AutoCloseable` warning on Java 21:** Logged by Forge 1.16.5's bundled SpongePowered Mixin `0.8.4` / ASM `9.0` when inspecting Java 21 class files (major version 65). This warning is harmless on Java 21 and does not appear on Java 11/17.
- **Native backend availability:** `Panama-CPU-AVX2` is compiled for Linux `x86_64` with AVX2 + OpenMP and requires Java 21 with `--enable-preview --enable-native-access=ALL-UNNAMED`. On Windows, macOS, ARM64, or Java 11/17, MultiForge automatically falls back to `Java-Parallel-CPU` with identical results.
- **Entity denylist:** Players, villagers, and wandering traders stay on the main server thread by default for maximum mod/AI safety.

---

## Building from Source & Running Tests

Requirements: Linux `x86_64`, `gcc` (with OpenMP), JDK 21, and `curl`.

```bash
# 1. Fetch official Forge 1.16.5-36.2.39 libraries into .forge-cache/
bash scripts/bootstrap_forge.sh

# 2. Compile libmultiforge_native.so and dist/multiforge-1.16.5-<VERSION>.jar
bash build.sh

# 3. Run unit tests (JavaParallelBackend + Panama-CPU-AVX2)
bash tests/run_unit_tests.sh
```

Environment variables supported by the Python test runners:
- `MULTIFORGE_TEST_DIR`, `MULTIFORGE_MOD_JAR`, `MULTIFORGE_MODPACK_DIR`
- `JAVA21_BIN`, `JAVA17_BIN`
- `RCON_PORT`, `RCON_PASSWORD`

---

## Project Links

- License: [MIT](LICENSE)
- Changelog: [CHANGELOG.md](CHANGELOG.md)
- Contributing: [CONTRIBUTING.md](CONTRIBUTING.md)
- Security: [SECURITY.md](SECURITY.md)
