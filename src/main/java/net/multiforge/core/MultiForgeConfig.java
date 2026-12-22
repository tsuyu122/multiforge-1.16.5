package net.multiforge.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Production configuration for MultiForge 1.16.5.
 * Loaded from and persisted to {@code config/multiforge.toml} without external TOML runtime dependencies.
 */
public final class MultiForgeConfig {

    public boolean enabled = true;
    public boolean parallelExplosions = true;
    public boolean parallelExplosionExposure = true;
    public boolean regionParallelEntities = true;
    public int entityParallelThreshold = 64;
    public boolean parallelMobTicking = false;
    public boolean chunkFastPath = true;
    public boolean unlockBackgroundThreads = true;
    public int backgroundThreads = 0; // 0 = auto: min(cores - 1, 24)

    public int initialRegions = 4;
    public int maxRegions = 0; // 0 = auto: max(4, cores / 2)
    public int minRegionChunkSpan = 4;
    public int computeWorkerThreads = 0; // 0 = auto: cores
    public int memoryWorkerThreads = 0; // 0 = auto: min(8, max(2, cores / 2))
    public int terrainGenThreads = 0; // 0 = auto: cores

    public double targetTickBudgetMs = 25.0;
    public double splitMsptThreshold = 32.0;
    public double mergeMsptThreshold = 12.0;
    public int hysteresisTicks = 100;
    public long regionTimeoutMs = 5000L;

    public boolean nativeBackendEnabled = true;
    public boolean gpuEnabled = false;
    public String entityDenylist = "minecraft:player,minecraft:villager,minecraft:wandering_trader";

    private volatile Set<String> parsedDenylist = parseDenylist(entityDenylist);

    public int effectiveMaxRegions() {
        if (maxRegions > 0) return Math.max(4, maxRegions);
        return Math.max(4, Runtime.getRuntime().availableProcessors() / 2);
    }

    public int effectiveComputeThreads() {
        if (computeWorkerThreads > 0) return computeWorkerThreads;
        return Math.max(2, Runtime.getRuntime().availableProcessors());
    }

    public int effectiveMemoryThreads() {
        if (memoryWorkerThreads > 0) return memoryWorkerThreads;
        return Math.min(8, Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
    }

    public int effectiveTerrainThreads() {
        if (terrainGenThreads > 0) return terrainGenThreads;
        return Math.max(2, Runtime.getRuntime().availableProcessors());
    }

    public int effectiveBackgroundThreads() {
        if (backgroundThreads > 0) return Math.max(1, backgroundThreads);
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(1, Math.min(24, cores - 1));
    }

    public boolean isEntityDenylisted(String registryName) {
        if (registryName == null) return true;
        return parsedDenylist.contains(registryName);
    }

    private static Set<String> parseDenylist(String csv) {
        if (csv == null || csv.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> set = new HashSet<>();
        for (String part : csv.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                set.add(trimmed);
            }
        }
        return Collections.unmodifiableSet(set);
    }

    public static MultiForgeConfig loadOrCreate(Path path) {
        MultiForgeConfig cfg = new MultiForgeConfig();
        if (Files.isRegularFile(path)) {
            try {
                String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                cfg.applyToml(content);
            } catch (IOException ignored) {
            }
        }
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.write(path, cfg.toToml().getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
        return cfg;
    }

    public void reloadFrom(Path path) {
        if (!Files.isRegularFile(path)) return;
        try {
            String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            applyToml(content);
        } catch (IOException ignored) {
        }
    }

    public void applyToml(String content) {
        Map<String, String> kv = new HashMap<>();
        String section = "";
        for (String rawLine : content.split("\\r?\\n")) {
            String line = stripComment(rawLine).trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).trim();
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim();
            String val = line.substring(eq + 1).trim();
            if (val.length() >= 2 && ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'")))) {
                val = val.substring(1, val.length() - 1);
            }
            String fullKey = section.isEmpty() ? key : (section + "." + key);
            kv.put(fullKey, val);
            kv.put(key, val);
        }

        enabled = getBool(kv, "general.enabled", enabled);
        parallelExplosions = getBool(kv, "explosions.parallelExplosions", parallelExplosions);
        parallelExplosionExposure = getBool(kv, "explosions.parallelExplosionExposure", parallelExplosionExposure);
        regionParallelEntities = getBool(kv, "entities.regionParallelEntities", regionParallelEntities);
        entityParallelThreshold = Math.max(8, getInt(kv, "entities.entityParallelThreshold", entityParallelThreshold));
        parallelMobTicking = getBool(kv, "entities.parallelMobTicking", parallelMobTicking);
        chunkFastPath = getBool(kv, "chunks.chunkFastPath", chunkFastPath);
        unlockBackgroundThreads = getBool(kv, "threading.unlockBackgroundThreads", unlockBackgroundThreads);
        backgroundThreads = Math.max(0, getInt(kv, "threading.backgroundThreads", backgroundThreads));
        initialRegions = Math.max(4, getInt(kv, "regions.initialRegions", initialRegions));
        maxRegions = Math.max(0, getInt(kv, "regions.maxRegions", maxRegions));
        minRegionChunkSpan = Math.max(2, getInt(kv, "regions.minRegionChunkSpan", minRegionChunkSpan));
        computeWorkerThreads = Math.max(0, getInt(kv, "threading.computeWorkerThreads", computeWorkerThreads));
        memoryWorkerThreads = Math.max(0, getInt(kv, "threading.memoryWorkerThreads", memoryWorkerThreads));
        terrainGenThreads = Math.max(0, getInt(kv, "threading.terrainGenThreads", terrainGenThreads));
        targetTickBudgetMs = getDouble(kv, "regions.targetTickBudgetMs", targetTickBudgetMs);
        splitMsptThreshold = getDouble(kv, "regions.splitMsptThreshold", splitMsptThreshold);
        mergeMsptThreshold = getDouble(kv, "regions.mergeMsptThreshold", mergeMsptThreshold);
        hysteresisTicks = Math.max(10, getInt(kv, "regions.hysteresisTicks", hysteresisTicks));
        regionTimeoutMs = Math.max(1000L, getLong(kv, "threading.regionTimeoutMs", regionTimeoutMs));
        nativeBackendEnabled = getBool(kv, "native.nativeBackendEnabled", nativeBackendEnabled);
        gpuEnabled = getBool(kv, "native.gpuEnabled", gpuEnabled);
        if (kv.containsKey("entities.entityDenylist")) {
            entityDenylist = kv.get("entities.entityDenylist");
        }
        parsedDenylist = parseDenylist(entityDenylist);
    }

    public String toToml() {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("# MultiForge 1.16.5 Configuration\n\n");
        sb.append("[general]\n");
        sb.append("enabled = ").append(enabled).append("\n\n");

        sb.append("[explosions]\n");
        sb.append("# Parallelize 16x16x16 explosion raymarching across compute threads\n");
        sb.append("parallelExplosions = ").append(parallelExplosions).append("\n");
        sb.append("# Parallelize entity exposure checks for >= 16 entities in blast radius\n");
        sb.append("parallelExplosionExposure = ").append(parallelExplosionExposure).append("\n\n");

        sb.append("[entities]\n");
        sb.append("# Enable spatial region multithreading for safe entities (TNT, items, arrows, falling blocks, projectiles)\n");
        sb.append("regionParallelEntities = ").append(regionParallelEntities).append("\n");
        sb.append("# Minimum safe entities in active regions before dispatching worker threads\n");
        sb.append("entityParallelThreshold = ").append(entityParallelThreshold).append("\n");
        sb.append("# Experimental: also parallelize non-denylisted MobEntity ticking across regions (keep false for max mod safety)\n");
        sb.append("parallelMobTicking = ").append(parallelMobTicking).append("\n");
        sb.append("# Comma-separated entity registry IDs never ticked off-thread\n");
        sb.append("entityDenylist = \"").append(entityDenylist).append("\"\n\n");

        sb.append("[chunks]\n");
        sb.append("# Lock-free loaded-chunk fast path for MultiForge worker threads\n");
        sb.append("chunkFastPath = ").append(chunkFastPath).append("\n\n");

        sb.append("[threading]\n");
        sb.append("# Uncap vanilla Util background worker pool (vanilla hardcodes max 7 threads)\n");
        sb.append("unlockBackgroundThreads = ").append(unlockBackgroundThreads).append("\n");
        sb.append("# 0 = auto (min(cores - 1, 24))\n");
        sb.append("backgroundThreads = ").append(backgroundThreads).append("\n");
        sb.append("# 0 = auto (availableProcessors)\n");
        sb.append("computeWorkerThreads = ").append(computeWorkerThreads).append("\n");
        sb.append("memoryWorkerThreads = ").append(memoryWorkerThreads).append("\n");
        sb.append("terrainGenThreads = ").append(terrainGenThreads).append("\n");
        sb.append("# Circuit breaker timeout (ms) preventing ServerHangWatchdog deadlocks\n");
        sb.append("regionTimeoutMs = ").append(regionTimeoutMs).append("\n\n");

        sb.append("[regions]\n");
        sb.append("initialRegions = ").append(initialRegions).append("\n");
        sb.append("# 0 = auto (max(4, cores / 2))\n");
        sb.append("maxRegions = ").append(maxRegions).append("\n");
        sb.append("minRegionChunkSpan = ").append(minRegionChunkSpan).append("\n");
        sb.append("targetTickBudgetMs = ").append(targetTickBudgetMs).append("\n");
        sb.append("splitMsptThreshold = ").append(splitMsptThreshold).append("\n");
        sb.append("mergeMsptThreshold = ").append(mergeMsptThreshold).append("\n");
        sb.append("hysteresisTicks = ").append(hysteresisTicks).append("\n\n");

        sb.append("[native]\n");
        sb.append("# Use Java 21 Panama FFM AVX2/OpenMP backend when available; auto-falls back to JavaParallelBackend\n");
        sb.append("nativeBackendEnabled = ").append(nativeBackendEnabled).append("\n");
        sb.append("gpuEnabled = ").append(gpuEnabled).append("\n");
        return sb.toString();
    }

    private static String stripComment(String s) {
        boolean inQuotes = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') inQuotes = !inQuotes;
            if (c == '#' && !inQuotes) return s.substring(0, i);
        }
        return s;
    }

    private static boolean getBool(Map<String, String> kv, String key, boolean def) {
        String v = kv.get(key);
        if (v == null) return def;
        if ("true".equalsIgnoreCase(v)) return true;
        if ("false".equalsIgnoreCase(v)) return false;
        return def;
    }

    private static int getInt(Map<String, String> kv, String key, int def) {
        String v = kv.get(key);
        if (v == null) return def;
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static long getLong(Map<String, String> kv, String key, long def) {
        String v = kv.get(key);
        if (v == null) return def;
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double getDouble(Map<String, String> kv, String key, double def) {
        String v = kv.get(key);
        if (v == null) return def;
        try {
            return Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
