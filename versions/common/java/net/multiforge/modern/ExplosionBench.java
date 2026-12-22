package net.multiforge.modern;

import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ExplosionDamageCalculator;

/**
 * Times the block raymarch on one thread and on the workers, at a real place in the world.
 * Nothing is destroyed and no entity is touched.
 */
public final class ExplosionBench {

    private static final int WARMUP = 50;
    private static final int ROUNDS = 200;

    private ExplosionBench() {
    }

    /** @param explosion any explosion centred on the given point, only passed to block callbacks */
    public static String run(ServerLevel level, Explosion explosion, double x, double y, double z, float radius) {
        ModernEngine engine = ModernEngine.get();
        ExplosionDamageCalculator calculator = new ExplosionDamageCalculator();
        int[] slices = { 1, Math.max(1, Math.min(engine.threads(), 8)) };
        long[] nanos = new long[2];
        int blocks = 0;
        for (int round = 0; round < WARMUP + ROUNDS; round++) {
            for (int mode = 0; mode < 2; mode++) {
                long start = System.nanoTime();
                Set<BlockPos> hit = ExplosionKernel.raymarch(explosion, level, calculator, x, y, z, radius, slices[mode]);
                if (hit == null) {
                    return "[MultiForge Bench] Failed: chunks around this point are not loaded, or a worker timed out";
                }
                if (round >= WARMUP) {
                    nanos[mode] += System.nanoTime() - start;
                    blocks = hit.size();
                }
            }
        }
        double single = nanos[0] / 1e6 / ROUNDS;
        double parallel = nanos[1] / 1e6 / ROUNDS;
        return String.format("[MultiForge Bench radius %.1f, ~%d blocks] 1 thread=%.3f ms | %d threads=%.3f ms | %.2fx",
            radius, blocks, single, slices[1], parallel, single / parallel);
    }
}
