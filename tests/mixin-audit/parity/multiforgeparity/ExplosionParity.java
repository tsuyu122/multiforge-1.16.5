package multiforgeparity;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.fluid.Fluid;
import net.minecraft.fluid.FluidState;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.crafting.RecipeManager;
import net.minecraft.profiler.IProfiler;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.tags.ITagCollectionSupplier;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.SoundEvent;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.util.registry.Bootstrap;
import net.minecraft.util.registry.DynamicRegistries;
import net.minecraft.world.DimensionType;
import net.minecraft.world.Explosion;
import net.minecraft.world.ITickList;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.AbstractChunkProvider;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.IChunk;
import net.minecraft.world.storage.ISpawnWorldInfo;
import net.minecraft.world.storage.MapData;
import net.multiforge.forge.MultiForgeEngine;
import net.multiforge.forge.MultiForgeHooks;

/**
 * Runs the real {@code Explosion.explode()} twice on a minimal in-memory world, once with
 * MultiForge disabled and once enabled, and requires the same blocks and random draws. No
 * server is started.
 */
public final class ExplosionParity {

    private ExplosionParity() {
    }

    public static void run() throws Exception {
        Bootstrap.func_151354_b();
        Field overworld = DimensionType.class.getDeclaredField("field_236004_h_");
        overworld.setAccessible(true);
        FakeWorld world = new FakeWorld((DimensionType) overworld.get(null));

        double[][] centres = { {8.5, 64.5, 8.5}, {0.3, 63.0, -0.7}, {-31.9, 2.0, 47.1}, {5.0, 254.0, 5.0} };
        float[] radii = { 2.0f, 4.0f, 7.0f };
        int compared = 0;
        for (long seed = 1; seed <= 4; seed++) {
            for (double[] centre : centres) {
                for (float radius : radii) {
                    world.fill(seed, centre, 3);
                    compareBlocks(world, centre, radius, seed);
                    compared++;
                }
            }
        }
        System.out.println("PARITY blocks ok, " + compared + " explosions");

        world.fill(99L, centres[0], 8);
        compareExposure(world, centres[0]);
    }

    private static void compareBlocks(FakeWorld world, double[] c, float radius, long seed) {
        List<BlockPos> vanilla = explode(world, c, radius, seed, false);
        long vanillaNext = world.field_73012_v.nextLong();
        long before = MultiForgeEngine.get().metrics().getParallelExplosions();
        List<BlockPos> modded = explode(world, c, radius, seed, true);
        long moddedNext = world.field_73012_v.nextLong();
        String at = " (seed " + seed + ", radius " + radius + ", y " + c[1] + ")";
        check(MultiForgeEngine.get().metrics().getParallelExplosions() == before + 1, "the parallel path did not run" + at);
        check(!vanilla.isEmpty(), "nothing was hit, the case proves nothing" + at);
        check(vanilla.equals(modded), "blocks differ: vanilla=" + vanilla.size() + " multiforge=" + modded.size() + at);
        check(vanillaNext == moddedNext, "random stream differs" + at);
    }

    private static List<BlockPos> explode(FakeWorld world, double[] c, float radius, long seed, boolean enabled) {
        MultiForgeEngine.get().config().enabled = enabled;
        world.field_73012_v.setSeed(seed * 31L);
        Explosion explosion = new Explosion(world, null, null, null, c[0], c[1], c[2], radius, false, Explosion.Mode.BREAK);
        explosion.func_77278_a();
        return new ArrayList<>(explosion.func_180343_e());
    }

    /** The mod's copy of getBlockDensity against vanilla's, for entities behind rubble. */
    private static void compareExposure(FakeWorld world, double[] c) {
        MultiForgeEngine.get().config().enabled = true;
        Random random = new Random(7L);
        for (int i = 0; i < 40; i++) {
            ItemEntity item = new ItemEntity(world, c[0] + random.nextInt(9) - 4 + random.nextDouble(),
                c[1] + random.nextInt(5) - 2, c[2] + random.nextInt(9) - 4 + random.nextDouble(),
                new ItemStack(Items.field_221574_b));
            // Larger than an item, so partial cover gives many different values.
            item.func_174826_a(item.func_174813_aQ().func_72314_b(0.4, 0.8, 0.4));
            world.entities.add(item);
        }
        Vector3d centre = new Vector3d(c[0], c[1], c[2]);
        List<Float> vanilla = new ArrayList<>();
        for (Entity entity : world.entities) {
            vanilla.add(Explosion.func_222259_a(centre, entity));
        }

        long before = MultiForgeEngine.get().metrics().getParallelExposures();
        List<Float> modded = new ArrayList<>();
        world.afterEntityList = () -> {
            for (Entity entity : world.entities) {
                modded.add(MultiForgeHooks.cachedExposure(centre, entity));
            }
        };
        // The detonate event is the only hook between the entity list and the damage loop.
        // Forge's bus drops events until mod loading starts it, which never happens here.
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.start();
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
            (net.minecraftforge.event.world.ExplosionEvent.Detonate event) -> world.afterEntityList.run());
        new Explosion(world, null, null, null, c[0], c[1], c[2], 4.0f, false, Explosion.Mode.NONE).func_77278_a();
        world.afterEntityList = () -> { };
        check(MultiForgeEngine.get().metrics().getParallelExposures() == before + 1, "exposure was not computed in parallel");

        // With no listener asking, only the redirect inside explode() can trigger the computation.
        long inside = MultiForgeEngine.get().metrics().getParallelExposures();
        new Explosion(world, null, null, null, c[0], c[1], c[2], 4.0f, false, Explosion.Mode.NONE).func_77278_a();
        check(MultiForgeEngine.get().metrics().getParallelExposures() == inside + 1, "explode() does not use the cache");
        world.entities.clear();

        check(vanilla.equals(modded), "exposure differs:\n vanilla=" + vanilla + "\n modded=" + modded);
        check(vanilla.stream().distinct().count() > 2, "exposure values are too uniform to prove anything");
        System.out.println("PARITY exposure ok, " + vanilla.size() + " entities");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    /** Stands in for interfaces the explosion never meaningfully uses. */
    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }

    private static Object zero(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0;
        }
        return null;
    }

    private static final class FakeWorld extends World {
        final Map<BlockPos, BlockState> blocks = new HashMap<>();
        final List<Entity> entities = new ArrayList<>();
        Runnable afterEntityList = () -> { };
        private final IChunk chunk;

        FakeWorld(DimensionType type) {
            super(stub(ISpawnWorldInfo.class, (p, m, a) -> zero(m.getReturnType())), World.field_234918_g_, type,
                profiler(), false, false, 0L);
            this.chunk = stub(IChunk.class, (p, m, a) -> {
                if (a != null && a.length == 1 && a[0] instanceof BlockPos) {
                    if (m.getReturnType() == BlockState.class) {
                        return func_180495_p((BlockPos) a[0]);
                    }
                    if (m.getReturnType() == FluidState.class) {
                        return func_204610_c((BlockPos) a[0]);
                    }
                }
                return zero(m.getReturnType());
            });
        }

        private static Supplier<IProfiler> profiler() {
            IProfiler profiler = stub(IProfiler.class, (p, m, a) -> zero(m.getReturnType()));
            return () -> profiler;
        }

        /** Rubble of mixed blast resistance, with water, inside the build height. */
        void fill(long seed, double[] c, int sparseness) {
            blocks.clear();
            Random random = new Random(seed);
            Block[] palette = { Blocks.field_150346_d, Blocks.field_150348_b, Blocks.field_150347_e,
                Blocks.field_150359_w, Blocks.field_150343_Z, Blocks.field_150355_j };
            BlockPos origin = new BlockPos(c[0], c[1], c[2]);
            for (int x = -10; x <= 10; x++) {
                for (int y = -10; y <= 10; y++) {
                    for (int z = -10; z <= 10; z++) {
                        BlockPos pos = origin.func_177982_a(x, y, z);
                        if (pos.func_177956_o() >= 0 && pos.func_177956_o() < 256 && random.nextInt(sparseness) == 0) {
                            blocks.put(pos, palette[random.nextInt(palette.length)].func_176223_P());
                        }
                    }
                }
            }
        }

        @Override
        public BlockState func_180495_p(BlockPos pos) {
            if (pos.func_177956_o() < 0 || pos.func_177956_o() >= 256) {
                return Blocks.field_201940_ji.func_176223_P();
            }
            return blocks.getOrDefault(pos, Blocks.field_150350_a.func_176223_P());
        }

        @Override
        public FluidState func_204610_c(BlockPos pos) {
            return func_180495_p(pos).func_204520_s();
        }

        @Override
        public TileEntity func_175625_s(BlockPos pos) {
            return null;
        }

        @Override
        public IChunk func_217353_a(int x, int z, ChunkStatus status, boolean load) {
            return chunk;
        }

        @Override
        public List<Entity> func_175674_a(Entity except, AxisAlignedBB box, Predicate<? super Entity> filter) {
            return new ArrayList<>(entities);
        }

        @Override
        public void func_184148_a(PlayerEntity player, double x, double y, double z, SoundEvent sound, SoundCategory category, float volume, float pitch) {
        }

        @Override
        public void func_217378_a(PlayerEntity player, int type, BlockPos pos, int data) {
        }

        @Override
        public void func_184133_a(PlayerEntity player, BlockPos pos, SoundEvent sound, SoundCategory category, float volume, float pitch) {
        }

        // The rest of World is never reached by an explosion.
        @Override public void func_184138_a(BlockPos pos, BlockState from, BlockState to, int flags) { }
        @Override public void func_217384_a(PlayerEntity player, Entity entity, SoundEvent sound, SoundCategory category, float volume, float pitch) { }
        @Override public Entity func_73045_a(int id) { return null; }
        @Override public MapData func_217406_a(String name) { return null; }
        @Override public void func_217399_a(MapData data) { }
        @Override public int func_217395_y() { return 0; }
        @Override public void func_175715_c(int id, BlockPos pos, int progress) { }
        @Override public Scoreboard func_96441_U() { return null; }
        @Override public RecipeManager func_199532_z() { return null; }
        @Override public ITagCollectionSupplier func_205772_D() { return null; }
        @Override public ITickList<Block> func_205220_G_() { return null; }
        @Override public ITickList<Fluid> func_205219_F_() { return null; }
        @Override public AbstractChunkProvider func_72863_F() { return null; }
        @Override public DynamicRegistries func_241828_r() { return null; }
        @Override public Biome func_225604_a_(int x, int y, int z) { return null; }
        @Override public List<? extends PlayerEntity> func_217369_A() { return new ArrayList<>(); }
    }
}
