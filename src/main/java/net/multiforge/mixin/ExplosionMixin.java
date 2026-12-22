package net.multiforge.mixin;

import net.minecraft.world.Explosion;
import net.multiforge.forge.MultiForgeHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Ultra-thin Mixin entrypoint for Explosion (zero JDK-typed @Shadow fields).
 */
@Mixin(value = Explosion.class, remap = false)
public abstract class ExplosionMixin {

    @Inject(method = "func_77278_a()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void multiforge$parallelExplode(CallbackInfo ci) {
        if (MultiForgeHooks.handleParallelExplosion((Explosion) (Object) this)) {
            ci.cancel();
        }
    }
}
