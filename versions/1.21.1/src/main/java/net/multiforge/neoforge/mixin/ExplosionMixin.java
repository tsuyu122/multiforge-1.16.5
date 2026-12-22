package net.multiforge.neoforge.mixin;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.multiforge.modern.ExplosionKernel;
import net.multiforge.modern.ExposureCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces only the block raymarch. Events, entity damage and knockback stay vanilla,
 * so other mods keep seeing them.
 */
@Mixin(Explosion.class)
public abstract class ExplosionMixin {

    @Shadow @Final private Level level;
    @Shadow @Final private double x;
    @Shadow @Final private double y;
    @Shadow @Final private double z;
    @Shadow @Final private float radius;
    @Shadow @Final private ExplosionDamageCalculator damageCalculator;

    @Unique
    private Set<BlockPos> multiforge$blocks;

    @Inject(method = "explode", at = @At("HEAD"))
    private void multiforge$collect(CallbackInfo ci) {
        ExposureCache.end();
        multiforge$blocks = ExplosionKernel.collect((Explosion) (Object) this, level, damageCalculator, x, y, z, radius);
    }

    /**
     * With the blocks already computed, the outer ray loop runs zero times. Ordinal 0 is an
     * unused local ({@code int i = 16}); ordinal 1 is the bound of {@code j < 16}.
     */
    @ModifyConstant(method = "explode", constant = @Constant(intValue = 16, ordinal = 1))
    private int multiforge$skipVanillaRays(int rays) {
        return multiforge$blocks == null ? rays : 0;
    }

    @ModifyArg(method = "explode", at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;addAll(Ljava/util/Collection;)Z", remap = false), index = 0)
    private Collection<? extends BlockPos> multiforge$useBlocks(Collection<? extends BlockPos> vanilla) {
        return multiforge$blocks == null ? vanilla : multiforge$blocks;
    }

    @ModifyArg(method = "explode", at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/event/EventHooks;onExplosionDetonate(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/Explosion;Ljava/util/List;D)V", remap = false), index = 2)
    private List<Entity> multiforge$watchEntities(List<Entity> entities) {
        ExposureCache.begin(level, x, y, z, radius * 2.0f, entities);
        return entities;
    }

    @Inject(method = "explode", at = @At("RETURN"))
    private void multiforge$forgetEntities(CallbackInfo ci) {
        ExposureCache.end();
    }

    @Inject(method = "getSeenPercent", at = @At("HEAD"), cancellable = true)
    private static void multiforge$cachedExposure(Vec3 centre, Entity entity, CallbackInfoReturnable<Float> cir) {
        float seen = ExposureCache.lookup(centre, entity);
        if (seen >= 0.0f) {
            cir.setReturnValue(seen);
        }
    }
}
