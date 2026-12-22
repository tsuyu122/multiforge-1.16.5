package net.multiforge.mixin;

import net.minecraft.profiler.EmptyProfiler;
import net.minecraft.profiler.IProfiler;
import net.minecraft.world.World;
import net.multiforge.core.scheduler.AdaptiveTickExecutor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Returns EmptyProfiler for off-thread MultiForge workers so vanilla's
 * non-thread-safe Profiler never races or throws on push/pop.
 */
@Mixin(value = World.class, remap = false)
public abstract class WorldMixin {

    @Inject(method = "func_217381_Z()Lnet/minecraft/profiler/IProfiler;", at = @At("HEAD"), cancellable = true, remap = false)
    private void multiforge$safeProfiler(CallbackInfoReturnable<IProfiler> cir) {
        if (AdaptiveTickExecutor.isWorkerThread()) {
            cir.setReturnValue(EmptyProfiler.field_219906_a);
        }
    }
}
