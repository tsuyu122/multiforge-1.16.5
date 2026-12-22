package net.multiforge.mixin;

import net.minecraft.util.Util;
import net.multiforge.forge.MultiForgeEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Uncaps vanilla's hardcoded 7-thread limit in Util.makeExecutor so chunk generation,
 * DataFixer, and world I/O scale cleanly across high-core Xeon/EPYC servers.
 * Uses @ModifyArg on MathHelper.clamp instead of @ModifyConstant(7) so it composes
 * cleanly alongside ModernFix's perf.boost_worker_count mixin.
 */
@Mixin(value = Util.class, remap = false)
public abstract class UtilMixin {

    @ModifyArg(
        method = "func_240979_a_(Ljava/lang/String;)Ljava/util/concurrent/ExecutorService;",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/util/math/MathHelper;func_76125_a(III)I",
            remap = false
        ),
        index = 2,
        require = 0,
        remap = false
    )
    private static int multiforge$uncapBackgroundThreads(int originalMax) {
        MultiForgeEngine engine = MultiForgeEngine.get();
        if (engine.config().enabled && engine.config().unlockBackgroundThreads) {
            return engine.config().effectiveBackgroundThreads();
        }
        return originalMax;
    }
}
