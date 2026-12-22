package net.multiforge.modern;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;

/**
 * Loaded chunks around an explosion, looked up on the server thread so that workers never
 * enter the chunk source. Workers only read, while the server thread waits for them.
 */
final class ChunkSnapshot implements BlockGetter {

    private final ServerLevel level;
    private final LevelChunk[] chunks;
    private final int minX;
    private final int minZ;
    private final int sizeX;
    private final int sizeZ;

    private ChunkSnapshot(ServerLevel level, LevelChunk[] chunks, int minX, int minZ, int sizeX, int sizeZ) {
        this.level = level;
        this.chunks = chunks;
        this.minX = minX;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
    }

    /** Null if any chunk in the square is not fully loaded. */
    static ChunkSnapshot capture(ServerLevel level, double x, double z, double reach) {
        int minX = ((int) Math.floor(x - reach)) >> 4;
        int maxX = ((int) Math.floor(x + reach)) >> 4;
        int minZ = ((int) Math.floor(z - reach)) >> 4;
        int maxZ = ((int) Math.floor(z + reach)) >> 4;
        int sizeX = maxX - minX + 1;
        int sizeZ = maxZ - minZ + 1;
        LevelChunk[] chunks = new LevelChunk[sizeX * sizeZ];
        for (int dx = 0; dx < sizeX; dx++) {
            for (int dz = 0; dz < sizeZ; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(minX + dx, minZ + dz);
                if (chunk == null) {
                    return null;
                }
                chunks[dx * sizeZ + dz] = chunk;
            }
        }
        return new ChunkSnapshot(level, chunks, minX, minZ, sizeX, sizeZ);
    }

    private LevelChunk chunkAt(BlockPos pos) {
        int dx = (pos.getX() >> 4) - minX;
        int dz = (pos.getZ() >> 4) - minZ;
        if (dx < 0 || dx >= sizeX || dz < 0 || dz >= sizeZ) {
            throw new IllegalStateException("Block " + pos + " is outside the explosion snapshot");
        }
        return chunks[dx * sizeZ + dz];
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        if (level.isOutsideBuildHeight(pos)) {
            return Blocks.VOID_AIR.defaultBlockState();
        }
        return chunkAt(pos).getBlockState(pos);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return level.isOutsideBuildHeight(pos) ? null : chunkAt(pos).getBlockEntities().get(pos);
    }

    @Override
    public int getHeight() {
        return level.getHeight();
    }

    @Override
    public int getMinBuildHeight() {
        return level.getMinBuildHeight();
    }
}
