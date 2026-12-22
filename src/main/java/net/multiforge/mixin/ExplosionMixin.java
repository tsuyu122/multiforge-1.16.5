package net.multiforge.mixin;

import java.util.Collection;
import java.util.List;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.world.Explosion;
import net.multiforge.forge.MultiForgeHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Ultra-thin Mixin entrypoint for Explosion (zero JDK-typed @Shadow fields). Only the block
 * raymarch is replaced; events, entity damage and knockback stay vanilla.
 */
@Mixin(value = Explosion.class, remap = false)
public abstract class ExplosionMixin {

    @Inject(method = "func_77278_a()V", at = @At("HEAD"), remap = false)
    private void multiforge$collect(CallbackInfo ci) {
        MultiForgeHooks.beforeExplosion((Explosion) (Object) this);
    }

    /**
     * With the blocks already computed, the outer ray loop runs zero times. Ordinal 0 is an
     * unused local ({@code int i = 16}); ordinal 1 is the bound of {@code j < 16}.
     */
    @ModifyConstant(method = "func_77278_a()V", constant = @Constant(intValue = 16, ordinal = 1), remap = false)
    private int multiforge$skipVanillaRays(int rays) {
        return MultiForgeHooks.rayCount(rays);
    }

    @ModifyArg(method = "func_77278_a()V", at = @At(value = "INVOKE", target = "Ljava/util/List;addAll(Ljava/util/Collection;)Z", remap = false), index = 0, remap = false)
    private Collection<?> multiforge$useBlocks(Collection<?> vanilla) {
        return MultiForgeHooks.takeBlocks(vanilla);
    }

    @ModifyArg(method = "func_77278_a()V", at = @At(value = "INVOKE", target = "Lnet/minecraftforge/event/ForgeEventFactory;onExplosionDetonate(Lnet/minecraft/world/World;Lnet/minecraft/world/Explosion;Ljava/util/List;D)V", remap = false), index = 2, remap = false)
    private List<Entity> multiforge$watchEntities(List<Entity> entities) {
        MultiForgeHooks.watchEntities((Explosion) (Object) this, entities);
        return entities;
    }

    @Inject(method = "func_77278_a()V", at = @At("RETURN"), remap = false)
    private void multiforge$forgetEntities(CallbackInfo ci) {
        MultiForgeHooks.afterExplosion();
    }

    /** A redirect, not an injection into the method: CallbackInfoReturnable needs java.lang.Float. */
    @Redirect(method = "func_77278_a()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/Explosion;func_222259_a(Lnet/minecraft/util/math/vector/Vector3d;Lnet/minecraft/entity/Entity;)F", remap = false), remap = false)
    private float multiforge$cachedExposure(Vector3d centre, Entity entity) {
        float seen = MultiForgeHooks.cachedExposure(centre, entity);
        return seen >= 0.0f ? seen : Explosion.func_222259_a(centre, entity);
    }
}
