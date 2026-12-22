package net.multiforge.mixin;

import net.minecraft.entity.Entity;
import net.minecraft.world.server.ServerWorld;
import net.multiforge.forge.MultiForgeHooks;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Ultra-thin Mixin entrypoint for ServerWorld with zero java.* method/field descriptors,
 * allowing Mixin 0.8.4 (ASM 9.1) to load cleanly on Java 11, Java 17, and Java 21.
 */
@Mixin(value = ServerWorld.class, remap = false)
public abstract class ServerWorldMixin {

    @Inject(method = "<init>", at = @At("RETURN"), remap = false)
    private void multiforge$initConcurrentCollections(CallbackInfo ci) {
        MultiForgeHooks.initServerWorld((ServerWorld) (Object) this);
    }

    @Inject(method = "func_217479_a(Lnet/minecraft/entity/Entity;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void multiforge$bufferEntityTick(Entity entity, CallbackInfo ci) {
        if (MultiForgeHooks.tryBufferEntityTick((ServerWorld) (Object) this, entity)) {
            ci.cancel();
        }
    }

    @Inject(
        method = "func_72835_b(Ljava/util/function/BooleanSupplier;)V",
        at = @At(
            value = "FIELD",
            target = "Lnet/minecraft/world/server/ServerWorld;field_217492_a:Z",
            opcode = Opcodes.PUTFIELD,
            ordinal = 1,
            shift = At.Shift.BEFORE
        ),
        remap = false
    )
    private void multiforge$flushBufferedEntities(CallbackInfo ci) {
        MultiForgeHooks.flushServerWorld((ServerWorld) (Object) this);
    }
}
