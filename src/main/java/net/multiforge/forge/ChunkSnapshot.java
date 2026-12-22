package net.multiforge.forge;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.fluid.FluidState;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockReader;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.IChunk;

/**
 * Loaded chunks around an explosion, looked up on the server thread so that workers never
 * enter the chunk provider. Workers only read, while the server thread waits for them.
 */
final class ChunkSnapshot implements IBlockReader {

    private final World world;
    private final IChunk[] chunks;
    private final int minX;
    private final int minZ;
    private final int sizeX;
    private final int sizeZ;

    private ChunkSnapshot(World world, IChunk[] chunks, int minX, int minZ, int sizeX, int sizeZ) {
        this.world = world;
        this.chunks = chunks;
        this.minX = minX;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
    }

    /** Null if any chunk in the square is not fully loaded. */
    static ChunkSnapshot capture(World world, double x, double z, double reach) {
        int minX = ((int) Math.floor(x - reach)) >> 4;
        int maxX = ((int) Math.floor(x + reach)) >> 4;
        int minZ = ((int) Math.floor(z - reach)) >> 4;
        int maxZ = ((int) Math.floor(z + reach)) >> 4;
        int sizeX = maxX - minX + 1;
        int sizeZ = maxZ - minZ + 1;
        IChunk[] chunks = new IChunk[sizeX * sizeZ];
        for (int dx = 0; dx < sizeX; dx++) {
            for (int dz = 0; dz < sizeZ; dz++) {
                IChunk chunk = world.func_217353_a(minX + dx, minZ + dz, ChunkStatus.field_222617_m, false);
                if (chunk == null) {
                    return null;
                }
                chunks[dx * sizeZ + dz] = chunk;
            }
        }
        return new ChunkSnapshot(world, chunks, minX, minZ, sizeX, sizeZ);
    }

    private IChunk chunkAt(BlockPos pos) {
        int dx = (pos.func_177958_n() >> 4) - minX;
        int dz = (pos.func_177952_p() >> 4) - minZ;
        if (dx < 0 || dx >= sizeX || dz < 0 || dz >= sizeZ) {
            throw new IllegalStateException("Block " + pos + " is outside the explosion snapshot");
        }
        return chunks[dx * sizeZ + dz];
    }

    private static boolean outsideBuildHeight(BlockPos pos) {
        return pos.func_177956_o() < 0 || pos.func_177956_o() >= 256;
    }

    @Override
    public BlockState func_180495_p(BlockPos pos) {
        if (outsideBuildHeight(pos)) {
            return Blocks.field_201940_ji.func_176223_P();
        }
        return chunkAt(pos).func_180495_p(pos);
    }

    @Override
    public FluidState func_204610_c(BlockPos pos) {
        return func_180495_p(pos).func_204520_s();
    }

    @Override
    public TileEntity func_175625_s(BlockPos pos) {
        return outsideBuildHeight(pos) ? null : world.func_175625_s(pos);
    }
}
