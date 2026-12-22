package net.multiforge.modern;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.multiforge.core.scheduler.AdaptiveTickExecutor;

/**
 * Precomputed {@code Explosion.getSeenPercent} values for the explosion currently running on
 * the server thread. Anything that does not match exactly falls back to vanilla. A nested
 * explosion replaces the cache, so values computed before it changed blocks are not reused.
 */
public final class ExposureCache {

    private static ExposureCache current;

    private final Thread owner = Thread.currentThread();
    private final ServerLevel level;
    private final Vec3 centre;
    private final double range;
    private final List<Entity> entities;
    private Map<Entity, Seen> values;

    private ExposureCache(ServerLevel level, Vec3 centre, double range, List<Entity> entities) {
        this.level = level;
        this.centre = centre;
        this.range = range;
        this.entities = entities;
    }

    /** Remembers the entity list; nothing is computed until vanilla first asks for a value. */
    public static void begin(Level level, double x, double y, double z, double range, List<Entity> entities) {
        ModernSettings settings = ModernEngine.get().settings();
        current = settings.enabled && settings.parallelExposure && level instanceof ServerLevel
            && entities.size() >= settings.minExposureEntities
            ? new ExposureCache((ServerLevel) level, new Vec3(x, y, z), range, entities)
            : null;
    }

    public static void end() {
        current = null;
    }

    /** The cached value, or a negative number if vanilla has to compute it. */
    public static float lookup(Vec3 centre, Entity entity) {
        ExposureCache cache = current;
        if (cache == null || cache.owner != Thread.currentThread() || !cache.centre.equals(centre)) {
            return -1.0f;
        }
        if (cache.values == null) {
            cache.values = cache.compute();
        }
        Seen seen = cache.values.get(entity);
        // An entity that moved since (an enderman teleporting when hurt) is recomputed.
        return seen != null && seen.box.equals(entity.getBoundingBox()) ? seen.value : -1.0f;
    }

    private Map<Entity, Seen> compute() {
        Map<Entity, Seen> result = new IdentityHashMap<>();
        ChunkSnapshot snapshot = ChunkSnapshot.capture(level, centre.x, centre.z, range + 4.0);
        if (snapshot == null) {
            return result;
        }
        List<Entity> targets = new ArrayList<>();
        List<AABB> boxes = new ArrayList<>();
        for (Entity entity : entities) {
            if (Math.sqrt(entity.distanceToSqr(centre)) <= range) {
                targets.add(entity);
                boxes.add(entity.getBoundingBox());
            }
        }
        ModernEngine engine = ModernEngine.get();
        float[] seen = new float[targets.size()];
        int slices = Math.max(1, Math.min(engine.threads(), Math.min(8, targets.size())));
        boolean complete = engine.executor().runParallelSlices(slices, slice -> {
            // Interleaved, so entities behind the same wall spread over all workers.
            for (int i = slice; i < seen.length && !AdaptiveTickExecutor.isCancelled(); i += slices) {
                seen[i] = seenPercent(snapshot, centre, boxes.get(i), targets.get(i));
            }
        }, AdaptiveTickExecutor.afterStall(() -> level.getChunkSource().pollTask(), 20L));
        if (complete) {
            for (int i = 0; i < seen.length; i++) {
                result.put(targets.get(i), new Seen(boxes.get(i), seen[i]));
            }
            engine.metrics().incParallelExposures();
        }
        return result;
    }

    /** {@code Explosion.getSeenPercent}, ray for ray, reading blocks from the snapshot. */
    private static float seenPercent(BlockGetter blocks, Vec3 centre, AABB box, Entity entity) {
        double stepX = 1.0 / ((box.maxX - box.minX) * 2.0 + 1.0);
        double stepY = 1.0 / ((box.maxY - box.minY) * 2.0 + 1.0);
        double stepZ = 1.0 / ((box.maxZ - box.minZ) * 2.0 + 1.0);
        if (stepX < 0.0 || stepY < 0.0 || stepZ < 0.0) {
            return 0.0f;
        }
        double offsetX = (1.0 - Math.floor(1.0 / stepX) * stepX) / 2.0;
        double offsetZ = (1.0 - Math.floor(1.0 / stepZ) * stepZ) / 2.0;
        int missed = 0;
        int total = 0;
        for (double fx = 0.0; fx <= 1.0; fx += stepX) {
            for (double fy = 0.0; fy <= 1.0; fy += stepY) {
                for (double fz = 0.0; fz <= 1.0; fz += stepZ) {
                    Vec3 from = new Vec3(
                        Mth.lerp(fx, box.minX, box.maxX) + offsetX,
                        Mth.lerp(fy, box.minY, box.maxY),
                        Mth.lerp(fz, box.minZ, box.maxZ) + offsetZ);
                    ClipContext ray = new ClipContext(from, centre, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity);
                    if (blocks.clip(ray).getType() == HitResult.Type.MISS) {
                        missed++;
                    }
                    total++;
                }
            }
        }
        return (float) missed / (float) total;
    }

    private static final class Seen {
        final AABB box;
        final float value;

        Seen(AABB box, float value) {
            this.box = box;
            this.value = value;
        }
    }
}
