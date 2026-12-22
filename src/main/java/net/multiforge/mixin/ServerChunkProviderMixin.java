package net.multiforge.mixin;

import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.IChunk;
import net.minecraft.world.server.ServerChunkProvider;
import net.multiforge.forge.MultiForgeHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ultra-thin Mixin entrypoint for ServerChunkProvider lock-free chunk fast path.
 */
@Mixin(value = ServerChunkProvider.class, priority = 500, remap = false)
public abstract class ServerChunkProviderMixin {

    @Inject(
        method = "func_212849_a_(IILnet/minecraft/world/chunk/ChunkStatus;Z)Lnet/minecraft/world/chunk/IChunk;",
        at = @At("HEAD"),
        cancellable = true,
        remap = false
    )
    private void multiforge$workerChunkFastPath(
        int chunkX,
        int chunkZ,
        ChunkStatus requiredStatus,
        boolean load,
        CallbackInfoReturnable<IChunk> cir
    ) {
        if (MultiForgeHooks.tryWorkerChunkFastPath((ServerChunkProvider) (Object) this, chunkX, chunkZ, requiredStatus, load)) {
            cir.setReturnValue(MultiForgeHooks.consumeFastPathResult());
        }
    }
}
