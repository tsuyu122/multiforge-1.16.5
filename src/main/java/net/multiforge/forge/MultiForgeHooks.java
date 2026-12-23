package net.multiforge.forge;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.world.Explosion;
import net.minecraft.world.ExplosionContext;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.IChunk;
import net.minecraft.world.server.ChunkHolder;
import net.minecraft.world.server.ServerChunkProvider;
import net.minecraft.world.server.ServerWorld;
import net.multiforge.core.region.AdaptiveRegionTree;
import net.multiforge.core.scheduler.AdaptiveTickExecutor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Reflection-cached helper hooks invoked by thin Mixin entrypoints so SpongePowered Mixin
 * 0.8.4 (ASM 9.1) never parses JDK-typed @Shadow/@Unique descriptors under Java 21.
 */
public final class MultiForgeHooks {

    private static final Logger LOGGER = LogManager.getLogger("MultiForge");

    // --- ServerWorld reflection handles ---
    private static final Field SW_NAVIGATIONS;
    private static final Field SW_ENTITIES_TO_ADD;
    private static final Field SW_ENTITIES_BY_ID;
    private static final Field SW_SERVER;
    private static final Method SW_REMOVE_FROM_CHUNK;

    // --- ServerChunkProvider reflection handles ---
    private static final Field SCP_MAIN_THREAD;
    private static final Method SCP_GET_HOLDER;

    // --- Explosion reflection handles ---
    private static final Field EXP_WORLD;
    private static final Field EXP_X;
    private static final Field EXP_Y;
    private static final Field EXP_Z;
    private static final Field EXP_RADIUS;
    private static final Field EXP_CONTEXT;

    static {
        try {
            SW_NAVIGATIONS = ServerWorld.class.getDeclaredField("field_217495_I");
            SW_NAVIGATIONS.setAccessible(true);
            SW_ENTITIES_TO_ADD = ServerWorld.class.getDeclaredField("field_217499_z");
            SW_ENTITIES_TO_ADD.setAccessible(true);
            SW_ENTITIES_BY_ID = ServerWorld.class.getDeclaredField("field_217498_x");
            SW_ENTITIES_BY_ID.setAccessible(true);
            SW_SERVER = ServerWorld.class.getDeclaredField("field_73061_a");
            SW_SERVER.setAccessible(true);
            SW_REMOVE_FROM_CHUNK = ServerWorld.class.getDeclaredMethod("func_217454_n", Entity.class);
            SW_REMOVE_FROM_CHUNK.setAccessible(true);

            SCP_MAIN_THREAD = ServerChunkProvider.class.getDeclaredField("field_217241_g");
            SCP_MAIN_THREAD.setAccessible(true);
            SCP_GET_HOLDER = ServerChunkProvider.class.getDeclaredMethod("func_217213_a", long.class);
            SCP_GET_HOLDER.setAccessible(true);

            EXP_WORLD = Explosion.class.getDeclaredField("field_77287_j");
            EXP_WORLD.setAccessible(true);
            EXP_X = Explosion.class.getDeclaredField("field_77284_b");
            EXP_X.setAccessible(true);
            EXP_Y = Explosion.class.getDeclaredField("field_77285_c");
            EXP_Y.setAccessible(true);
            EXP_Z = Explosion.class.getDeclaredField("field_77282_d");
            EXP_Z.setAccessible(true);
            EXP_RADIUS = Explosion.class.getDeclaredField("field_77280_f");
            EXP_RADIUS.setAccessible(true);
            EXP_CONTEXT = Explosion.class.getDeclaredField("field_234893_k_");
            EXP_CONTEXT.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final Map<ServerWorld, EntityBuffer> WORLD_BUFFERS =
        Collections.synchronizedMap(new IdentityHashMap<>());
    private static final ThreadLocal<IChunk> FAST_PATH_RESULT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> BYPASS_BUFFER = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private MultiForgeHooks() {
    }

    public static void initServerWorld(ServerWorld world) {
        try {
            SW_NAVIGATIONS.set(world, ConcurrentHashMap.newKeySet());
            SW_ENTITIES_TO_ADD.set(world, new ConcurrentLinkedQueue<Entity>());
        } catch (Throwable t) {
            LOGGER.warn("[MultiForge] Could not swap ServerWorld collections cleanly: {}", t.toString());
        }
    }

    public static void forgetServerWorld(ServerWorld world) {
        WORLD_BUFFERS.remove(world);
    }

    /** Region trees by dimension, for the admin command. */
    public static Map<String, AdaptiveRegionTree> regionTrees() {
        Map<String, AdaptiveRegionTree> trees = new java.util.TreeMap<>();
        synchronized (WORLD_BUFFERS) {
            for (Map.Entry<ServerWorld, EntityBuffer> e : WORLD_BUFFERS.entrySet()) {
                trees.put(e.getKey().func_234923_W_().func_240901_a_().toString(), e.getValue().regionTree);
            }
        }
        return trees;
    }

    public static boolean tryBufferEntityTick(ServerWorld world, Entity entity) {
        if (BYPASS_BUFFER.get() || AdaptiveTickExecutor.isWorkerThread()) {
            return false;
        }
        MultiForgeEngine engine = MultiForgeEngine.get();
        if (engine.isRegionParallelEligible(entity)) {
            EntityBuffer buf = WORLD_BUFFERS.get(world);
            if (buf == null) {
                buf = new EntityBuffer(engine.newRegionTree());
                WORLD_BUFFERS.put(world, buf);
            }
            buf.eligible++;
            // Deferring changes the order vanilla ticks in (TNT cannons depend on it), so only
            // do it once the previous tick had enough entities to be worth splitting.
            if (buf.lastEligible >= engine.config().entityParallelThreshold) {
                buf.entities.add(entity);
                return true;
            }
        }
        engine.metrics().addSequentialEntityTicks(1L);
        return false;
    }

    @SuppressWarnings("unchecked")
    public static void flushServerWorld(ServerWorld world) {
        EntityBuffer buf = WORLD_BUFFERS.get(world);
        if (buf == null) {
            return;
        }
        buf.lastEligible = buf.eligible;
        buf.eligible = 0;
        if (buf.entities.isEmpty()) {
            buf.regionTree.idle();
            return;
        }
        List<Entity> buffered = buf.entities;
        Consumer<Entity> tickConsumer = e -> {
            Boolean prev = BYPASS_BUFFER.get();
            BYPASS_BUFFER.set(Boolean.TRUE);
            try {
                world.func_217479_a(e);
            } finally {
                BYPASS_BUFFER.set(prev);
            }
        };

        try {
            // Chunk tasks change the world under the workers: serve them only if one is stuck.
            BooleanSupplier pump = AdaptiveTickExecutor.afterStall(
                () -> world.func_72863_F().func_217234_d(), 20L);
            flushBufferedEntities(world, buf.regionTree, buffered, tickConsumer, pump);

            Int2ObjectMap<Entity> entitiesById = (Int2ObjectMap<Entity>) SW_ENTITIES_BY_ID.get(world);
            for (int i = 0; i < buffered.size(); i++) {
                Entity e = buffered.get(i);
                if (e.field_70128_L) {
                    SW_REMOVE_FROM_CHUNK.invoke(world, e);
                    entitiesById.remove(e.func_145782_y());
                    world.removeEntityComplete(e, e instanceof ServerPlayerEntity);
                }
            }
        } catch (Throwable t) {
            MultiForgeEngine.get().metrics().incWorkerErrors();
            LOGGER.error("[MultiForge] Error flushing region entities:", t);
        } finally {
            buffered.clear();
        }
    }

    public static boolean tryWorkerChunkFastPath(
        ServerChunkProvider scp,
        int chunkX,
        int chunkZ,
        ChunkStatus requiredStatus,
        boolean load
    ) {
        try {
            Thread mainThread = (Thread) SCP_MAIN_THREAD.get(scp);
            if (Thread.currentThread() == mainThread) {
                return false;
            }
            if (!AdaptiveTickExecutor.isWorkerThread()) {
                return false;
            }
            MultiForgeEngine engine = MultiForgeEngine.get();
            if (!engine.config().enabled || !engine.config().chunkFastPath) {
                return false;
            }
            ChunkHolder holder = (ChunkHolder) SCP_GET_HOLDER.invoke(scp, ChunkPos.func_77272_a(chunkX, chunkZ));
            if (holder != null) {
                Chunk ticking = holder.func_219298_c();
                if (ticking != null) {
                    engine.metrics().incChunkFastPathHits();
                    FAST_PATH_RESULT.set(ticking);
                    return true;
                }
                IChunk last = holder.func_219287_e();
                if (last instanceof Chunk) {
                    engine.metrics().incChunkFastPathHits();
                    FAST_PATH_RESULT.set(last);
                    return true;
                }
            }
            if (!load) {
                FAST_PATH_RESULT.set(null);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static IChunk consumeFastPathResult() {
        IChunk res = FAST_PATH_RESULT.get();
        FAST_PATH_RESULT.remove();
        return res;
    }

    private static final ThreadLocal<Set<BlockPos>> PENDING_BLOCKS = new ThreadLocal<>();

    /** Runs the block raymarch in parallel, if it can; vanilla does it otherwise. */
    public static void beforeExplosion(Explosion self) {
        ExposureCache.end();
        PENDING_BLOCKS.remove();
        try {
            World world = (World) EXP_WORLD.get(self);
            float radius = EXP_RADIUS.getFloat(self);
            MultiForgeEngine engine = MultiForgeEngine.get();
            if (!engine.shouldParallelizeExplosion(world, radius)) {
                return;
            }
            long start = System.nanoTime();
            Set<BlockPos> blocks = ExplosionKernel.collect(
                self, world, (ExplosionContext) EXP_CONTEXT.get(self),
                EXP_X.getDouble(self), EXP_Y.getDouble(self), EXP_Z.getDouble(self), radius,
                explosionPump(world));
            if (blocks != null) {
                PENDING_BLOCKS.set(blocks);
                engine.metrics().incParallelExplosions();
                engine.metrics().addExplosionNanos(System.nanoTime() - start);
            }
        } catch (Throwable t) {
            MultiForgeEngine.get().metrics().incWorkerErrors();
            LOGGER.error("[MultiForge] Parallel explosion failed, falling back to vanilla:", t);
        }
    }

    /** Zero rays for vanilla when the blocks are already known. */
    public static int rayCount(int vanilla) {
        return PENDING_BLOCKS.get() == null ? vanilla : 0;
    }

    public static Collection<?> takeBlocks(Collection<?> vanilla) {
        Set<BlockPos> blocks = PENDING_BLOCKS.get();
        if (blocks == null) {
            return vanilla;
        }
        PENDING_BLOCKS.remove();
        return blocks;
    }

    public static void watchEntities(Explosion self, List<Entity> entities) {
        try {
            World world = (World) EXP_WORLD.get(self);
            float radius = EXP_RADIUS.getFloat(self);
            MultiForgeEngine engine = MultiForgeEngine.get();
            if (engine.config().parallelExplosionExposure && engine.shouldParallelizeExplosion(world, radius)) {
                Vector3d centre = new Vector3d(EXP_X.getDouble(self), EXP_Y.getDouble(self), EXP_Z.getDouble(self));
                ExposureCache.begin(world, centre, radius * 2.0f, entities);
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void afterExplosion() {
        ExposureCache.end();
    }

    public static float cachedExposure(Vector3d centre, Entity entity) {
        return ExposureCache.lookup(centre, entity);
    }

    /** Explosion workers only read the world, so pending tasks wait unless a worker is stuck. */
    static BooleanSupplier explosionPump(World world) {
        return world instanceof ServerWorld
            ? AdaptiveTickExecutor.afterStall(() -> ((ServerWorld) world).func_72863_F().func_217234_d(), 20L)
            : null;
    }

    private static void flushBufferedEntities(
        ServerWorld world,
        AdaptiveRegionTree tree,
        List<Entity> buffered,
        Consumer<Entity> consumer,
        BooleanSupplier pump
    ) {
        int count = buffered.size();
        MultiForgeEngine engine = MultiForgeEngine.get();
        int threshold = engine.config().entityParallelThreshold;

        if (count >= threshold) {
            Map<Integer, List<Entity>> buckets = new HashMap<>();
            List<Entity> borderEntities = new ArrayList<>();
            int parallelCount = 0;
            for (int i = 0; i < count; i++) {
                Entity e = buffered.get(i);
                int ecx = MathHelper.func_76128_c(e.func_226277_ct_()) >> 4;
                int ecz = MathHelper.func_76128_c(e.func_226281_cx_()) >> 4;
                AdaptiveRegionTree.Region reg = tree.findRegion(ecx, ecz);
                if (!reg.isInteriorChunk(ecx, ecz)) {
                    borderEntities.add(e);
                } else {
                    buckets.computeIfAbsent(reg.id, k -> new ArrayList<>()).add(e);
                    parallelCount++;
                }
            }
            if (buckets.size() > 1 && parallelCount >= threshold) {
                engine.metrics().addParallelEntityTicks(parallelCount);
                engine.executor().tickRegions(
                    tree.getRegions(),
                    region -> {
                        List<Entity> list = buckets.get(region.id);
                        if (list != null) {
                            for (int i = 0; i < list.size() && !AdaptiveTickExecutor.isCancelled(); i++) {
                                Entity e = list.get(i);
                                if (!e.field_70128_L) {
                                    try {
                                        world.func_217390_a(consumer, e);
                                    } catch (Throwable t) {
                                        engine.executor().handleWorkerException("Entity tick of " + e, t);
                                    }
                                }
                            }
                        }
                    },
                    region -> {
                        List<Entity> list = buckets.get(region.id);
                        return list == null ? 0L : (long) list.size();
                    },
                    pump
                );
                splitLargest(tree, buckets, threshold);
                tree.rebalanceAuto();
                if (!borderEntities.isEmpty()) {
                    engine.metrics().addSequentialEntityTicks(borderEntities.size());
                    for (int i = 0; i < borderEntities.size(); i++) {
                        Entity e = borderEntities.get(i);
                        if (!e.field_70128_L) {
                            world.func_217390_a(consumer, e);
                        }
                    }
                }
                return;
            }
            // Takes effect next tick; this one still runs sequentially.
            splitLargest(tree, buckets, threshold);
        } else {
            tree.idle();
        }

        engine.metrics().addSequentialEntityTicks(count);
        for (int i = 0; i < count; i++) {
            Entity e = buffered.get(i);
            if (!e.field_70128_L) {
                world.func_217390_a(consumer, e);
            }
        }
    }

    /** Splits the most crowded region, however many other regions hold entities. */
    private static void splitLargest(AdaptiveRegionTree tree, Map<Integer, List<Entity>> buckets, int threshold) {
        List<Entity> largest = null;
        for (List<Entity> bucket : buckets.values()) {
            if (largest == null || bucket.size() > largest.size()) {
                largest = bucket;
            }
        }
        if (largest != null && largest.size() >= threshold) {
            splitCrowdedRegion(tree, largest, threshold / 2);
        }
    }

    private static void splitCrowdedRegion(AdaptiveRegionTree tree, List<Entity> crowd, int minPerSide) {
        int[] cx = new int[crowd.size()];
        int[] cz = new int[crowd.size()];
        for (int i = 0; i < cx.length; i++) {
            Entity e = crowd.get(i);
            cx[i] = MathHelper.func_76128_c(e.func_226277_ct_()) >> 4;
            cz[i] = MathHelper.func_76128_c(e.func_226281_cx_()) >> 4;
        }
        tree.splitByLoad(tree.findRegion(cx[0], cz[0]), cx, cz, minPerSide);
    }

    private static final class EntityBuffer {
        final List<Entity> entities = new ArrayList<>();
        final AdaptiveRegionTree regionTree;
        /** Eligible entities seen this tick and in the previous one. */
        int eligible;
        int lastEligible;

        EntityBuffer(AdaptiveRegionTree regionTree) {
            this.regionTree = regionTree;
        }
    }
}
