package net.multiforge.test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.multiforge.modern.ExplosionBench;
import net.multiforge.modern.ModernEngine;

/** Runs the same explosion through vanilla and through MultiForge and compares the blocks. */
public final class ExplosionParity {

    private static final Block[] MATERIALS = {
        Blocks.DIRT, Blocks.STONE, Blocks.AIR, Blocks.OAK_PLANKS, Blocks.OBSIDIAN,
        Blocks.GLASS, Blocks.WATER, Blocks.SAND, Blocks.OAK_LEAVES, Blocks.COBBLESTONE,
    };

    private ExplosionParity() {
    }

    /**
     * The GameTest server picks a random position for each run, so fixed far-away centres are
     * checked too: a coordinate-dependent difference then fails every time.
     */
    public static BlockPos[] centres(BlockPos testCentre) {
        return new BlockPos[] {
            testCentre,
            new BlockPos(8, 90, 8),
            new BlockPos(-1_000_000, 90, -1_000_000),
            new BlockPos(12_345_678, 90, -9_876_543),
            new BlockPos(-14_999_992, 90, 14_999_992),
            new BlockPos(29_000_000, 90, 29_000_000),
        };
    }

    /** Null on success, otherwise what went wrong. */
    public static String check(ServerLevel level, BlockPos centre, Supplier<Explosion> explosion) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                level.getChunk((centre.getX() >> 4) + dx, (centre.getZ() >> 4) + dz);
            }
        }
        for (BlockPos pos : BlockPos.betweenClosed(centre.offset(-6, -6, -6), centre.offset(6, 6, 6))) {
            int pick = Math.floorMod(pos.getX() * 31 + pos.getY() * 17 + pos.getZ() * 13, MATERIALS.length);
            level.setBlock(pos, MATERIALS[pick].defaultBlockState(), 2);
        }
        level.setBlock(centre, Blocks.AIR.defaultBlockState(), 2);

        ModernEngine engine = ModernEngine.get();
        boolean wasEnabled = engine.settings().enabled;
        try {
            int total = 0;
            for (long seed = 1; seed <= 20; seed++) {
                List<BlockPos> vanilla = run(level, explosion, seed, false);
                long vanillaNext = level.random.nextLong();
                long before = engine.metrics().getParallelExplosions();
                List<BlockPos> parallel = run(level, explosion, seed, true);
                // Same blocks is not enough: if vanilla's ray loop also ran, it drew random numbers too.
                if (level.random.nextLong() != vanillaNext) {
                    return "seed " + seed + ": the random stream differs, so the vanilla ray loop was not skipped";
                }
                if (engine.metrics().getParallelExplosions() != before + 1) {
                    return "seed " + seed + ": the parallel path did not run";
                }
                if (!vanilla.equals(parallel)) {
                    List<BlockPos> missing = new ArrayList<>(vanilla);
                    missing.removeAll(parallel);
                    List<BlockPos> extra = new ArrayList<>(parallel);
                    extra.removeAll(vanilla);
                    boolean stable = vanilla.equals(run(level, explosion, seed, false));
                    return "seed " + seed + " at " + centre + ": vanilla=" + vanilla.size() + " multiforge=" + parallel.size()
                        + " missing=" + missing + " extra=" + extra + " vanillaRepeatable=" + stable;
                }
                total += vanilla.size();
            }
            String bench = ExplosionBench.run(level, explosion.get(), centre.getX() + 0.5, centre.getY() + 0.5,
                centre.getZ() + 0.5, 4.0f);
            if (bench.contains("Failed")) {
                return bench;
            }
            if (centre.getX() == 8) {
                System.out.println(bench);
            }
            return total > 0 ? null : "the explosion affected no blocks, so nothing was compared";
        } finally {
            engine.settings().enabled = wasEnabled;
        }
    }

    /** Damage and knockback of a crowd must be identical with cached and vanilla exposure. */
    public static String checkEntities(ServerLevel level, BlockPos centre, Supplier<Explosion> explosion) {
        for (BlockPos pos : BlockPos.betweenClosed(centre.offset(-6, -3, -6), centre.offset(6, 6, 6))) {
            boolean wall = (pos.getX() - centre.getX() == 2 && (pos.getY() + pos.getZ()) % 3 != 0)
                || pos.getY() - centre.getY() == -3;
            level.setBlock(pos, (wall ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
        }
        ModernEngine engine = ModernEngine.get();
        boolean wasEnabled = engine.settings().enabled;
        try {
            String vanilla = crowd(level, centre, explosion, false);
            long before = engine.metrics().getParallelExposures();
            String parallel = crowd(level, centre, explosion, true);
            if (engine.metrics().getParallelExposures() != before + 1) {
                return "the parallel exposure path did not run";
            }
            // 10 health and no motion for every pig would make the comparison meaningless.
            if (vanilla.matches("(10\\.0\\(0\\.0, 0\\.0, 0\\.0\\);)+")) {
                return "the explosion did not touch any entity";
            }
            return vanilla.equals(parallel) ? null : "entities differ\nvanilla:    " + vanilla + "\nmultiforge: " + parallel;
        } finally {
            engine.settings().enabled = wasEnabled;
        }
    }

    private static String crowd(ServerLevel level, BlockPos centre, Supplier<Explosion> explosion, boolean parallel) {
        ModernEngine.get().settings().enabled = parallel;
        level.random.setSeed(99);
        List<Pig> pigs = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            Pig pig = EntityType.PIG.create(level);
            pig.setNoAi(true);
            pig.setPos(centre.getX() - 2.3 + (i % 6) * 1.1, centre.getY() - 2.0, centre.getZ() - 2.7 + (i / 6) * 1.05);
            level.addFreshEntity(pig);
            pigs.add(pig);
        }
        explosion.get().explode();
        StringBuilder out = new StringBuilder();
        for (Pig pig : pigs) {
            out.append(pig.getHealth()).append(pig.getDeltaMovement()).append(';');
            pig.discard();
        }
        return out.toString();
    }

    private static List<BlockPos> run(ServerLevel level, Supplier<Explosion> explosion, long seed, boolean parallel) {
        ModernEngine.get().settings().enabled = parallel;
        level.random.setSeed(seed);
        Explosion e = explosion.get();
        e.explode();
        return new ArrayList<>(e.getToBlow());
    }
}
