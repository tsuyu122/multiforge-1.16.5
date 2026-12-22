package net.multiforge.forge;

import com.google.common.collect.Sets;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.block.BlockState;
import net.minecraft.enchantment.ProtectionEnchantment;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.item.TNTEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.AxisAlignedBB;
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
import net.minecraftforge.event.ForgeEventFactory;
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
    private static final Field EXP_SOURCE;
    private static final Field EXP_RADIUS;
    private static final Field EXP_CONTEXT;
    private static final Field EXP_AFFECTED_BLOCKS;
    private static final Field EXP_PLAYER_KNOCKBACK;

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
            EXP_SOURCE = Explosion.class.getDeclaredField("field_77283_e");
            EXP_SOURCE.setAccessible(true);
            EXP_RADIUS = Explosion.class.getDeclaredField("field_77280_f");
            EXP_RADIUS.setAccessible(true);
            EXP_CONTEXT = Explosion.class.getDeclaredField("field_234893_k_");
            EXP_CONTEXT.setAccessible(true);
            EXP_AFFECTED_BLOCKS = Explosion.class.getDeclaredField("field_77281_g");
            EXP_AFFECTED_BLOCKS.setAccessible(true);
            EXP_PLAYER_KNOCKBACK = Explosion.class.getDeclaredField("field_77288_k");
            EXP_PLAYER_KNOCKBACK.setAccessible(true);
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
                buf = new EntityBuffer(MultiForgeEngine.get().newRegionTree());
                WORLD_BUFFERS.put(world, buf);
            }
            buf.entities.add(entity);
            return true;
        }
        engine.metrics().addSequentialEntityTicks(1L);
        return false;
    }

    @SuppressWarnings("unchecked")
    public static void flushServerWorld(ServerWorld world) {
        EntityBuffer buf = WORLD_BUFFERS.get(world);
        if (buf == null || buf.entities.isEmpty()) {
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
            BooleanSupplier pump = () -> world.func_72863_F().func_217234_d();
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

    @SuppressWarnings("unchecked")
    public static boolean handleParallelExplosion(Explosion self) {
        // Once blocks or entities have been touched, rerunning vanilla would apply them twice.
        boolean applied = false;
        try {
            World world = (World) EXP_WORLD.get(self);
            float radius = EXP_RADIUS.getFloat(self);
            MultiForgeEngine engine = MultiForgeEngine.get();
            if (!engine.shouldParallelizeExplosion(world, radius)) {
                return false;
            }

            double originX = EXP_X.getDouble(self);
            double originY = EXP_Y.getDouble(self);
            double originZ = EXP_Z.getDouble(self);
            Entity source = (Entity) EXP_SOURCE.get(self);
            ExplosionContext context = (ExplosionContext) EXP_CONTEXT.get(self);
            List<BlockPos> affectedList = (List<BlockPos>) EXP_AFFECTED_BLOCKS.get(self);
            Map<PlayerEntity, Vector3d> playerKnockback = (Map<PlayerEntity, Vector3d>) EXP_PLAYER_KNOCKBACK.get(self);

            long collectStart = System.nanoTime();
            Set<BlockPos> affectedBlocks = collectParallelExplosionBlocks(
                self, world, context, originX, originY, originZ, radius
            );
            if (affectedBlocks == null) {
                return false;
            }
            engine.metrics().addExplosionNanos(System.nanoTime() - collectStart);
            applied = true;
            affectedList.addAll(affectedBlocks);

            float diameter = radius * 2.0f;
            int minX = MathHelper.func_76128_c(originX - (double) diameter - 1.0D);
            int maxX = MathHelper.func_76128_c(originX + (double) diameter + 1.0D);
            int minY = MathHelper.func_76128_c(originY - (double) diameter - 1.0D);
            int maxY = MathHelper.func_76128_c(originY + (double) diameter + 1.0D);
            int minZ = MathHelper.func_76128_c(originZ - (double) diameter - 1.0D);
            int maxZ = MathHelper.func_76128_c(originZ + (double) diameter + 1.0D);
            List<Entity> list = world.func_72839_b(source, new AxisAlignedBB(minX, minY, minZ, maxX, maxY, maxZ));
            ForgeEventFactory.onExplosionDetonate(world, self, list, (double) diameter);

            Vector3d origin = new Vector3d(originX, originY, originZ);
            float[] exposures = computeParallelExposures(world, list, origin, diameter);

            int count = list.size();
            for (int i = 0; i < count; i++) {
                Entity entity = list.get(i);
                if (entity.func_180427_aV()) {
                    continue;
                }
                double distRatio = (double) MathHelper.func_76133_a(entity.func_195048_a(origin)) / (double) diameter;
                if (distRatio > 1.0D) {
                    continue;
                }
                double dx = entity.func_226277_ct_() - originX;
                double dy = (entity instanceof TNTEntity ? entity.func_226278_cu_() : entity.func_226280_cw_()) - originY;
                double dz = entity.func_226281_cx_() - originZ;
                double d13 = (double) MathHelper.func_76133_a(dx * dx + dy * dy + dz * dz);
                if (d13 == 0.0D) {
                    continue;
                }
                dx /= d13;
                dy /= d13;
                dz /= d13;
                double seen = exposures != null ? (double) exposures[i] : (double) Explosion.func_222259_a(origin, entity);
                double impact = (1.0D - distRatio) * seen;
                entity.func_70097_a(self.func_199591_b(), (float) ((int) ((impact * impact + impact) / 2.0D * 7.0D * (double) diameter + 1.0D)));
                double kb = impact;
                if (entity instanceof LivingEntity) {
                    kb = ProtectionEnchantment.func_92092_a((LivingEntity) entity, impact);
                }
                entity.func_213317_d(entity.func_213322_ci().func_72441_c(dx * kb, dy * kb, dz * kb));
                if (entity instanceof PlayerEntity) {
                    PlayerEntity player = (PlayerEntity) entity;
                    if (!player.func_175149_v() && (!player.func_184812_l_() || !player.field_71075_bZ.field_75100_b)) {
                        playerKnockback.put(player, new Vector3d(dx * impact, dy * impact, dz * impact));
                    }
                }
            }
            return true;
        } catch (Throwable t) {
            MultiForgeEngine.get().metrics().incWorkerErrors();
            LOGGER.error("[MultiForge] Parallel explosion failed ({}):",
                applied ? "partially applied, not rerunning" : "falling back to vanilla", t);
            return applied;
        }
    }

    private static Set<BlockPos> collectParallelExplosionBlocks(
        Explosion explosion,
        World world,
        ExplosionContext context,
        double originX,
        double originY,
        double originZ,
        float radius
    ) {
        MultiForgeEngine engine = MultiForgeEngine.get();
        engine.metrics().incParallelExplosions();

        final Set<BlockPos> affectedBlocks = Sets.newConcurrentHashSet();
        final BooleanSupplier pump = explosionPump(world);
        final long baseSeed = world.field_73012_v.nextLong();

        final int slices = engine.config().effectiveComputeThreads() >= 8 ? 8 : 4;
        final int step = 16 / slices;
        boolean complete = engine.executor().runParallelSlices(slices, slice -> {
            int jStart = slice * step;
            int jEnd = jStart + step;
            SplittableRandom rng = new SplittableRandom(baseSeed ^ ((long) slice * 0x9E3779B97F4A7C15L));
            BlockPos.Mutable mpos = new BlockPos.Mutable();
            int cachedCx = Integer.MIN_VALUE;
            int cachedCz = Integer.MIN_VALUE;
            IChunk cachedChunk = null;

            for (int j = jStart; j < jEnd && !AdaptiveTickExecutor.isCancelled(); j++) {
                double dirXBase = (double) ((float) j / 15.0f * 2.0f - 1.0f);
                for (int k = 0; k < 16; k++) {
                    double dirYBase = (double) ((float) k / 15.0f * 2.0f - 1.0f);
                    for (int l = 0; l < 16; l++) {
                        if (j != 0 && j != 15 && k != 0 && k != 15 && l != 0 && l != 15) {
                            continue;
                        }
                        double d0 = dirXBase;
                        double d1 = dirYBase;
                        double d2 = (double) ((float) l / 15.0f * 2.0f - 1.0f);
                        double d3 = Math.sqrt(d0 * d0 + d1 * d1 + d2 * d2);
                        d0 = (d0 / d3) * 0.30000001192092896D;
                        d1 = (d1 / d3) * 0.30000001192092896D;
                        d2 = (d2 / d3) * 0.30000001192092896D;

                        float f = radius * (0.7f + (float) rng.nextDouble() * 0.6f);
                        double d4 = originX;
                        double d6 = originY;
                        double d8 = originZ;

                        while (f > 0.0f) {
                            mpos.func_189532_c(d4, d6, d8);
                            int cx = mpos.func_177958_n() >> 4;
                            int cz = mpos.func_177952_p() >> 4;
                            if (cx != cachedCx || cz != cachedCz) {
                                cachedCx = cx;
                                cachedCz = cz;
                                cachedChunk = world.func_217353_a(cx, cz, ChunkStatus.field_222617_m, false);
                            }
                            if (cachedChunk != null) {
                                BlockState blockstate = cachedChunk.func_180495_p(mpos);
                                FluidState fluidstate = cachedChunk.func_204610_c(mpos);
                                Optional<Float> resistance = context.func_230312_a_(
                                    explosion, world, mpos, blockstate, fluidstate
                                );
                                if (resistance.isPresent()) {
                                    f -= (resistance.get() + 0.3f) * 0.3f;
                                }
                                if (f > 0.0f && context.func_230311_a_(explosion, world, mpos, blockstate, f)) {
                                    affectedBlocks.add(mpos.func_185334_h());
                                }
                            }
                            d4 += d0;
                            d6 += d1;
                            d8 += d2;
                            f -= 0.22500001f;
                        }
                    }
                }
            }
        }, pump);

        return complete ? affectedBlocks : null;
    }

    private static float[] computeParallelExposures(World world, List<Entity> list, Vector3d origin, float diameter) {
        MultiForgeEngine engine = MultiForgeEngine.get();
        int count = list.size();
        if (!engine.config().parallelExplosionExposure || count < 16) {
            return null;
        }
        float[] exposures = new float[count];
        int slices = Math.min(4, count);
        BooleanSupplier pump = explosionPump(world);
        engine.metrics().incParallelExposures();
        boolean complete = engine.executor().runParallelSlices(slices, s -> {
            for (int i = s; i < count; i += slices) {
                Entity ent = list.get(i);
                if (!ent.func_180427_aV()) {
                    double distRatio = (double) MathHelper.func_76133_a(ent.func_195048_a(origin)) / (double) diameter;
                    if (distRatio <= 1.0D) {
                        exposures[i] = Explosion.func_222259_a(origin, ent);
                    }
                }
            }
        }, pump);
        // null makes the caller compute each exposure on the server thread.
        return complete ? exposures : null;
    }

    /** Explosion workers only read the world, so pending tasks wait unless a worker is stuck. */
    private static BooleanSupplier explosionPump(World world) {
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
            if (buckets.size() == 1 && parallelCount >= threshold) {
                // Takes effect next tick; this one still runs sequentially.
                splitCrowdedRegion(tree, buckets.values().iterator().next(), threshold / 2);
            }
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

        EntityBuffer(AdaptiveRegionTree regionTree) {
            this.regionTree = regionTree;
        }
    }
}
