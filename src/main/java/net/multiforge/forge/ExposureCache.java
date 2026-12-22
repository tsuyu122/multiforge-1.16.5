package net.multiforge.forge;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RayTraceContext;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.world.IBlockReader;
import net.minecraft.world.World;
import net.multiforge.core.scheduler.AdaptiveTickExecutor;

/**
 * Precomputed {@code Explosion.getBlockDensity} values for the explosion currently running on
 * the server thread. Anything that does not match exactly falls back to vanilla. A nested
 * explosion replaces the cache, so values computed before it changed blocks are not reused.
 */
final class ExposureCache {

    private static final int MIN_ENTITIES = 16;
    private static volatile ExposureCache current;

    private final Thread owner = Thread.currentThread();
    private final World world;
    private final Vector3d centre;
    private final double range;
    private final List<Entity> entities;
    private Map<Entity, Seen> values;

    private ExposureCache(World world, Vector3d centre, double range, List<Entity> entities) {
        this.world = world;
        this.centre = centre;
        this.range = range;
        this.entities = entities;
    }

    /** Remembers the entity list; nothing is computed until vanilla first asks for a value. */
    static void begin(World world, Vector3d centre, double range, List<Entity> entities) {
        current = entities.size() >= MIN_ENTITIES ? new ExposureCache(world, centre, range, entities) : null;
    }

    static void end() {
        current = null;
    }

    /** The cached value, or a negative number if vanilla has to compute it. */
    static float lookup(Vector3d centre, Entity entity) {
        ExposureCache cache = current;
        if (cache == null || cache.owner != Thread.currentThread() || !cache.centre.equals(centre)) {
            return -1.0f;
        }
        if (cache.values == null) {
            cache.values = cache.compute();
        }
        Seen seen = cache.values.get(entity);
        // An entity that moved since (an enderman teleporting when hurt) is recomputed.
        return seen != null && seen.box.equals(entity.func_174813_aQ()) ? seen.value : -1.0f;
    }

    private Map<Entity, Seen> compute() {
        Map<Entity, Seen> result = new IdentityHashMap<>();
        ChunkSnapshot snapshot = ChunkSnapshot.capture(world, centre.field_72450_a, centre.field_72449_c, range + 4.0);
        if (snapshot == null) {
            return result;
        }
        List<Entity> targets = new ArrayList<>();
        List<AxisAlignedBB> boxes = new ArrayList<>();
        for (Entity entity : entities) {
            if (Math.sqrt(entity.func_195048_a(centre)) <= range) {
                targets.add(entity);
                boxes.add(entity.func_174813_aQ());
            }
        }
        MultiForgeEngine engine = MultiForgeEngine.get();
        float[] seen = new float[targets.size()];
        int slices = Math.max(1, Math.min(engine.config().effectiveComputeThreads(), Math.min(8, targets.size())));
        BooleanSupplier pump = MultiForgeHooks.explosionPump(world);
        boolean complete = engine.executor().runParallelSlices(slices, slice -> {
            // Interleaved, so entities behind the same wall spread over all workers.
            for (int i = slice; i < seen.length && !AdaptiveTickExecutor.isCancelled(); i += slices) {
                seen[i] = blockDensity(snapshot, centre, boxes.get(i), targets.get(i));
            }
        }, pump);
        if (complete) {
            for (int i = 0; i < seen.length; i++) {
                result.put(targets.get(i), new Seen(boxes.get(i), seen[i]));
            }
            engine.metrics().incParallelExposures();
        }
        return result;
    }

    /** {@code Explosion.getBlockDensity}, ray for ray, reading blocks from the snapshot. */
    private static float blockDensity(IBlockReader blocks, Vector3d centre, AxisAlignedBB box, Entity entity) {
        double stepX = 1.0 / ((box.field_72336_d - box.field_72340_a) * 2.0 + 1.0);
        double stepY = 1.0 / ((box.field_72337_e - box.field_72338_b) * 2.0 + 1.0);
        double stepZ = 1.0 / ((box.field_72334_f - box.field_72339_c) * 2.0 + 1.0);
        if (stepX < 0.0 || stepY < 0.0 || stepZ < 0.0) {
            return 0.0f;
        }
        double offsetX = (1.0 - Math.floor(1.0 / stepX) * stepX) / 2.0;
        double offsetZ = (1.0 - Math.floor(1.0 / stepZ) * stepZ) / 2.0;
        int missed = 0;
        int total = 0;
        // Float counters, as vanilla 1.16.5 has them: they change which points are sampled.
        for (float fx = 0.0f; fx <= 1.0f; fx = (float) (fx + stepX)) {
            for (float fy = 0.0f; fy <= 1.0f; fy = (float) (fy + stepY)) {
                for (float fz = 0.0f; fz <= 1.0f; fz = (float) (fz + stepZ)) {
                    Vector3d from = new Vector3d(
                        MathHelper.func_219803_d(fx, box.field_72340_a, box.field_72336_d) + offsetX,
                        MathHelper.func_219803_d(fy, box.field_72338_b, box.field_72337_e),
                        MathHelper.func_219803_d(fz, box.field_72339_c, box.field_72334_f) + offsetZ);
                    RayTraceContext ray = new RayTraceContext(
                        from, centre, RayTraceContext.BlockMode.COLLIDER, RayTraceContext.FluidMode.NONE, entity);
                    if (blocks.func_217299_a(ray).func_216346_c() == RayTraceResult.Type.MISS) {
                        missed++;
                    }
                    total++;
                }
            }
        }
        return (float) missed / (float) total;
    }

    private static final class Seen {
        final AxisAlignedBB box;
        final float value;

        Seen(AxisAlignedBB box, float value) {
            this.box = box;
            this.value = value;
        }
    }
}
