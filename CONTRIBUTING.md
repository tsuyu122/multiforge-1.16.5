# Contributing to MultiForge

Thank you for your interest in contributing! This project focuses on **clean, drop-in, server-only** multicore scaling for Forge and NeoForge servers.

## Requirements

- Linux `x86_64` (recommended for compiling the native AVX2/OpenMP library)
- `gcc` with OpenMP support (`libgomp`)
- JDK 21 (builds both the Java 8 base classes and the Java 21 `META-INF/versions/21` Panama FFM class)
- `curl` (used by `scripts/bootstrap_forge.sh` to fetch Forge `1.16.5-36.2.39` libraries locally)

## Local Setup & Build

```bash
# 1. Download Forge 1.16.5-36.2.39 libraries into .forge-cache/ (gitignored)
bash scripts/bootstrap_forge.sh

# 2. Build libmultiforge_native.so and dist/multiforge-1.16.5-<VERSION>.jar
bash build.sh

# 3. Run unit tests (both JavaParallelBackend and Java 21 Panama-CPU-AVX2)
bash tests/run_unit_tests.sh
```

> **Note:** Never commit Minecraft/Forge server JARs, decompiled `net/minecraft/*` sources, or compiled `dist/*.jar` artifacts into Git.

## Ports (1.18.2, 1.20.1, 1.21.1)

Each `versions/<minecraft>/` folder is its own Gradle project. Shared code is in `versions/common/`, and `net/multiforge/core` comes from the 1.16.5 sources.

```bash
cd versions/1.20.1
./gradlew build runGameTestServer   # JDK 17; 1.21.1 needs JDK 21
```

The game test compares blocks, random number use, entity damage and knockback with vanilla. It runs on the GameTest server, so no EULA is needed. Keep it passing, and extend it when you parallelize anything new.

Two traps already hit here: the first constant `16` in `Explosion.explode()` is an unused local, not the loop bound; and running chunk tasks while workers read blocks changes results (`AdaptiveTickExecutor.afterStall`).

## Coding Guidelines

1. **Keep Mixins ultra-thin:** Do not put `java.*`-typed `@Shadow`/`@Unique` fields or complex JDK signatures inside `@Mixin` classes. Delegate logic to `MultiForgeHooks` so SpongePowered Mixin `0.8.4` loads cleanly on Java 8, 11, 17, and 21.
2. **Thread safety first:** Any entity or world state mutated off-thread must be guarded by region isolation (`isInteriorChunk`) or dispatched back to the server thread.
3. **Preserve mod compatibility:** Prefer `@ModifyArg` / `require = 0` and explicit priorities over destructive `@Overwrite` or `@Redirect` injections.
4. **Update documentation:** When changing config keys, defaults, or commands, update `README.md` and `CHANGELOG.md`.

## Pull Requests

- Ensure `bash build.sh` and `bash tests/run_unit_tests.sh` pass cleanly.
- If modifying mixins or scheduler behavior, test against a real Forge `1.16.5` server with ModernFix and FerriteCore installed.
- Keep commits focused and describe the motivation and verification steps in the PR description.
