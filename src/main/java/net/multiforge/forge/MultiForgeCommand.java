package net.multiforge.forge;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.List;
import java.util.Map;
import net.minecraft.command.CommandSource;
import net.minecraft.command.Commands;
import net.minecraft.util.text.StringTextComponent;
import net.multiforge.core.MultiForgeConfig;
import net.multiforge.core.compute.ComputeBackend;
import net.multiforge.core.compute.JavaParallelBackend;
import net.multiforge.core.metrics.TickMetrics;
import net.multiforge.core.region.AdaptiveRegionTree;

/**
 * Administrative commands under {@code /multiforge}.
 */
public final class MultiForgeCommand {

    private MultiForgeCommand() {
    }

    public static LiteralArgumentBuilder<CommandSource> build() {
        return Commands.func_197057_a("multiforge")
            .requires(cs -> cs.func_197034_c(2))
            .executes(ctx -> showStatus(ctx.getSource()))
            .then(Commands.func_197057_a("status").executes(ctx -> showStatus(ctx.getSource())))
            .then(Commands.func_197057_a("regions").executes(ctx -> showRegions(ctx.getSource())))
            .then(Commands.func_197057_a("reload").executes(ctx -> reload(ctx.getSource())))
            .then(Commands.func_197057_a("reset").executes(ctx -> reset(ctx.getSource())))
            .then(Commands.func_197057_a("enable").executes(ctx -> setEnabled(ctx.getSource(), true)))
            .then(Commands.func_197057_a("disable").executes(ctx -> setEnabled(ctx.getSource(), false)))
            .then(Commands.func_197057_a("config").executes(ctx -> showConfig(ctx.getSource())))
            .then(Commands.func_197057_a("bench")
                .executes(ctx -> runBench(ctx.getSource(), 256))
                .then(Commands.func_197056_a("count", IntegerArgumentType.integer(16, 4096))
                    .executes(ctx -> runBench(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "count")))));
    }

    private static int showStatus(CommandSource source) {
        MultiForgeEngine engine = MultiForgeEngine.get();
        MultiForgeConfig cfg = engine.config();
        TickMetrics m = engine.metrics();
        TickMetrics.Snapshot s = m.snapshot();
        int regionCount = 0;
        for (AdaptiveRegionTree tree : MultiForgeHooks.regionTrees().values()) {
            regionCount += tree.getRegions().size();
        }

        source.func_197030_a(new StringTextComponent(String.format(
            "[MultiForge v%s] Enabled=%s | Backend=%s | Java=%s | Regions=%d (max %d per dimension) | BgThreads=%d",
            MultiForgeEngine.VERSION,
            cfg.enabled,
            engine.computeBackend().name(),
            System.getProperty("java.version"),
            regionCount,
            cfg.effectiveMaxRegions(),
            cfg.effectiveBackgroundThreads()
        )), false);

        source.func_197030_a(new StringTextComponent(String.format(
            "[MultiForge] TPS=%.2f | MSPT (1s/5s/60s)=%.2f/%.2f/%.2f ms | P95=%.2f ms | P99=%.2f ms",
            s.tps, s.avg1sMs, s.avg5sMs, s.avg60sMs, s.p95Ms, s.p99Ms
        )), false);

        source.func_197030_a(new StringTextComponent(String.format(
            "[MultiForge] ParallelEntities=%d (%.1f%%) | SeqEntities=%d | ParallelExplosions=%d (avg %.2f ms) | ChunkFastPathHits=%d | WorkerErrors=%d | TimeoutTrips=%d",
            m.getParallelEntityTicks(),
            m.parallelEntityShare(),
            m.getSequentialEntityTicks(),
            m.getParallelExplosions(),
            m.averageExplosionMs(),
            m.getChunkFastPathHits(),
            m.getWorkerErrors(),
            m.getTimeoutTrips()
        )), false);
        return 1;
    }

    private static int showRegions(CommandSource source) {
        for (Map.Entry<String, AdaptiveRegionTree> tree : MultiForgeHooks.regionTrees().entrySet()) {
            List<AdaptiveRegionTree.Region> regions = tree.getValue().getRegions();
            source.func_197030_a(new StringTextComponent(
                "[MultiForge] " + tree.getKey() + ": " + regions.size() + " regions"), false);
            for (AdaptiveRegionTree.Region r : regions) {
                source.func_197030_a(new StringTextComponent("  - " + r.toString() + " | lastEntities=" + r.getLastActiveChunkCount()), false);
            }
        }
        return 1;
    }

    private static int reload(CommandSource source) {
        MultiForgeEngine.get().reloadConfig();
        source.func_197030_a(new StringTextComponent("[MultiForge] Reloaded config/multiforge.toml"), true);
        return 1;
    }

    private static int reset(CommandSource source) {
        MultiForgeEngine.get().metrics().reset();
        source.func_197030_a(new StringTextComponent("[MultiForge] Metrics reset"), true);
        return 1;
    }

    private static int setEnabled(CommandSource source, boolean enabled) {
        MultiForgeEngine.get().config().enabled = enabled;
        source.func_197030_a(new StringTextComponent("[MultiForge] "
            + (enabled ? "Enabled" : "Disabled")
            + " until restart or /multiforge reload (config file unchanged)"), true);
        return 1;
    }

    private static int showConfig(CommandSource source) {
        MultiForgeConfig cfg = MultiForgeEngine.get().config();
        for (String line : cfg.toToml().split("\n")) {
            if (!line.isEmpty() && !line.startsWith("#")) {
                source.func_197030_a(new StringTextComponent(line), false);
            }
        }
        return 1;
    }

    private static int runBench(CommandSource source, int count) {
        MultiForgeEngine engine = MultiForgeEngine.get();
        int gx = 64, gy = 64, gz = 64;
        byte[] grid = new byte[gx * gy * gz];
        for (int y = 0; y < 32; y++) {
            for (int z = 0; z < gz; z++) {
                for (int x = 0; x < gx; x++) {
                    grid[(y * gz + z) * gx + x] = (byte) (y == 0 ? 255 : 6);
                }
            }
        }
        float[] px = new float[count];
        float[] py = new float[count];
        float[] pz = new float[count];
        float[] rad = new float[count];
        for (int i = 0; i < count; i++) {
            px[i] = 16.0f + (i & 31);
            py[i] = 33.0f;
            pz[i] = 16.0f + ((i >> 5) & 31);
            rad[i] = 4.0f;
        }
        byte[] out1 = new byte[grid.length];
        byte[] outN = new byte[grid.length];

        ComputeBackend singleRef = new JavaParallelBackend(null);
        long t0 = System.nanoTime();
        int hits1 = singleRef.raymarchExplosions(grid, gx, gy, gz, px, py, pz, rad, count, out1, 1);
        double singleMs = (System.nanoTime() - t0) / 1_000_000.0;

        int threads = engine.config().effectiveComputeThreads();
        long t1 = System.nanoTime();
        int hitsN = engine.computeBackend().raymarchExplosions(grid, gx, gy, gz, px, py, pz, rad, count, outN, threads);
        double parallelMs = (System.nanoTime() - t1) / 1_000_000.0;

        double speedup = parallelMs > 0.0 ? singleMs / parallelMs : 1.0;
        source.func_197030_a(new StringTextComponent(String.format(
            "[MultiForge Bench %d TNTs] 1-Thread=%.2f ms (%d hits) | %s (%dT)=%.2f ms (%d hits) | Speedup=%.2fx",
            count, singleMs, hits1, engine.computeBackend().name(), threads, parallelMs, hitsN, speedup
        )), false);
        return 1;
    }
}
