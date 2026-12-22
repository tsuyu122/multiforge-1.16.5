# Pterodactyl setup

## Option 1: Import the Egg

1. Go to **Admin -> Nests -> Import Egg** and select `egg-multiforge-1.16.5.json`.
2. Create a server with that Egg.
3. Choose the Docker image:
   - **`ghcr.io/pterodactyl/yolks:java_21`** (default) — enables ZGC and the embedded `Panama-CPU-AVX2` native library on Linux x86_64.
   - **`ghcr.io/pterodactyl/yolks:java_17`** — best compatibility for older 1.16.5 modpacks; in **Startup -> JVM Flags**, replace `-XX:+UseZGC -XX:+ZGenerational --enable-preview --enable-native-access=ALL-UNNAMED` with `-XX:+UseG1GC`.
4. Start the server once so `config/multiforge.toml` is generated, then run `/multiforge status` in the console to verify the active backend.

The install script pulls Forge `1.16.5-36.2.39` from `maven.minecraftforge.net` and `multiforge-1.16.5-<version>.jar` from this repo's GitHub Releases directly into `/home/container/mods/`.

## Option 2: Existing Forge 1.16.5 server

1. Upload `multiforge-1.16.5-1.0.0.jar` from [Releases](https://github.com/tsuyu122/multiforge-1.16.5/releases/latest) into `mods/`.
2. Keep your existing startup command, or switch to Java 21 + Panama flags if running on Linux x86_64:

```text
java -Xms128M -XX:MaxRAMPercentage=90.0 -XX:+UseZGC -XX:+ZGenerational --enable-preview --enable-native-access=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.util.jar=ALL-UNNAMED --add-opens=java.base/java.util.concurrent=ALL-UNNAMED --add-opens=java.base/java.security=ALL-UNNAMED --add-opens=java.base/java.lang.invoke=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/java.io=ALL-UNNAMED --add-opens=java.base/java.net=ALL-UNNAMED --add-opens=java.base/sun.nio.ch=ALL-UNNAMED --add-opens=java.base/java.lang.reflect=ALL-UNNAMED --add-exports=java.base/sun.security.util=ALL-UNNAMED -jar {{SERVER_JARFILE}} nogui
```

## Notes

- On CPUs with strict container CPU limits (e.g. `2`–`4` vCPUs), consider setting `backgroundThreads` and `computeWorkerThreads` in `config/multiforge.toml` to match your allocated cores instead of host cores.
- `Error loading class: java/lang/AutoCloseable` on Java 21 is a harmless warning from Forge 1.16.5's bundled Mixin `0.8.4` / ASM `9.0`.
