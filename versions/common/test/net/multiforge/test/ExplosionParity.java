package net.multiforge.test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.multiforge.modern.ModernEngine;

/** Runs the same explosion through vanilla and through MultiForge and compares the blocks. */
public final class ExplosionParity {

    private static final Block[] MATERIALS = {
        Blocks.DIRT, Blocks.STONE, Blocks.AIR, Blocks.OAK_PLANKS, Blocks.OBSIDIAN,
        Blocks.GLASS, Blocks.WATER, Blocks.SAND, Blocks.OAK_LEAVES, Blocks.COBBLESTONE,
    };

    private ExplosionParity() {
    }

    /** Null on success, otherwise what went wrong. */
    public static String check(ServerLevel level, BlockPos centre, Supplier<Explosion> explosion) {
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
                long before = engine.metrics().getParallelExplosions();
                List<BlockPos> parallel = run(level, explosion, seed, true);
                if (engine.metrics().getParallelExplosions() != before + 1) {
                    return "seed " + seed + ": the parallel path did not run";
                }
                if (!vanilla.equals(parallel)) {
                    return "seed " + seed + ": vanilla=" + vanilla.size() + " blocks, multiforge=" + parallel.size();
                }
                total += vanilla.size();
            }
            return total > 0 ? null : "the explosion affected no blocks, so nothing was compared";
        } finally {
            engine.settings().enabled = wasEnabled;
        }
    }

    private static List<BlockPos> run(ServerLevel level, Supplier<Explosion> explosion, long seed, boolean parallel) {
        ModernEngine.get().settings().enabled = parallel;
        level.random.setSeed(seed);
        Explosion e = explosion.get();
        e.explode();
        return new ArrayList<>(e.getToBlow());
    }
}
