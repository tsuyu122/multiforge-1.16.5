package net.multiforge.forge;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import net.minecraft.block.BlockState;
import net.minecraft.fluid.FluidState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Explosion;
import net.minecraft.world.ExplosionContext;
import net.minecraft.world.World;
import net.multiforge.core.scheduler.AdaptiveTickExecutor;

/**
 * The block raymarch of {@code Explosion.explode()}, split across workers. Random numbers are
 * drawn on the server thread in vanilla order, so the result matches vanilla.
 */
final class ExplosionKernel {

    /** Above this the chunk square gets large; vanilla handles it. */
    private static final float MAX_RADIUS = 32.0f;

    private ExplosionKernel() {
    }

    /** Returns the affected blocks, or null to let vanilla compute them. */
    static Set<BlockPos> collect(
        Explosion explosion, World world, ExplosionContext context,
        double x, double y, double z, float radius, BooleanSupplier pump
    ) {
        if (radius > MAX_RADIUS) {
            return null;
        }
        // Longest possible ray: strongest random roll, losing only the per-step decay.
        double reach = radius * 1.3f / 0.22500001f * 0.3 + 1.0;
        ChunkSnapshot snapshot = ChunkSnapshot.capture(world, x, z, reach);
        if (snapshot == null) {
            return null;
        }

        List<double[]> directions = Rays.DIRECTIONS;
        int rays = directions.size();
        float[] power = new float[rays];
        for (int i = 0; i < rays; i++) {
            power[i] = radius * (0.7f + world.field_73012_v.nextFloat() * 0.6f);
        }

        MultiForgeEngine engine = MultiForgeEngine.get();
        int slices = Math.max(2, Math.min(engine.config().effectiveComputeThreads(), 8));
        List<List<BlockPos>> hits = new ArrayList<>(slices);
        for (int s = 0; s < slices; s++) {
            hits.add(new ArrayList<>());
        }
        boolean complete = engine.executor().runParallelSlices(slices, slice -> {
            List<BlockPos> out = hits.get(slice);
            int end = rays * (slice + 1) / slices;
            for (int i = rays * slice / slices; i < end && !AdaptiveTickExecutor.isCancelled(); i++) {
                march(explosion, world, snapshot, context, x, y, z, directions.get(i), power[i], out);
            }
        }, pump);
        if (!complete) {
            return null;
        }

        // Ray order, so the set iterates like the one vanilla builds.
        Set<BlockPos> affected = new HashSet<>();
        for (List<BlockPos> part : hits) {
            affected.addAll(part);
        }
        return affected;
    }

    private static void march(
        Explosion explosion, World world, ChunkSnapshot snapshot, ExplosionContext context,
        double x, double y, double z, double[] direction, float power, List<BlockPos> out
    ) {
        for (float f = power; f > 0.0f; f -= 0.22500001f) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState block = snapshot.func_180495_p(pos);
            FluidState fluid = snapshot.func_204610_c(pos);
            // The calculator gets the world, as in vanilla: mods may expect one.
            Optional<Float> resistance = context.func_230312_a_(explosion, world, pos, block, fluid);
            if (resistance.isPresent()) {
                f -= (resistance.get() + 0.3f) * 0.3f;
            }
            if (f > 0.0f && context.func_230311_a_(explosion, world, pos, block, f)) {
                out.add(pos);
            }
            x += direction[0] * 0.3f;
            y += direction[1] * 0.3f;
            z += direction[2] * 0.3f;
        }
    }

    /** The 1352 unit vectors through the surface of a 16x16x16 grid, in vanilla order. */
    private static final class Rays {
        static final List<double[]> DIRECTIONS = build();

        private static List<double[]> build() {
            List<double[]> out = new ArrayList<>(1352);
            for (int j = 0; j < 16; j++) {
                for (int k = 0; k < 16; k++) {
                    for (int l = 0; l < 16; l++) {
                        if (j == 0 || j == 15 || k == 0 || k == 15 || l == 0 || l == 15) {
                            double dx = j / 15.0f * 2.0f - 1.0f;
                            double dy = k / 15.0f * 2.0f - 1.0f;
                            double dz = l / 15.0f * 2.0f - 1.0f;
                            double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
                            out.add(new double[] { dx / length, dy / length, dz / length });
                        }
                    }
                }
            }
            return out;
        }
    }
}
