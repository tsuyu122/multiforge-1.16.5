package net.multiforge.forge;

import net.minecraft.world.server.ServerWorld;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.server.FMLServerStoppingEvent;
import net.minecraftforge.fml.network.FMLNetworkConstants;
import org.apache.commons.lang3.tuple.Pair;

/**
 * Server-only Forge 1.16.5 entrypoint for MultiForge.
 */
@Mod("multiforge")
public final class MultiForgeMod {

    private long tickStartNs = 0L;

    public MultiForgeMod() {
        // Allow unmodified vanilla/Forge clients to join without requiring MultiForge client-side
        ModLoadingContext.get().registerExtensionPoint(
            ExtensionPoint.DISPLAYTEST,
            () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (remote, isServer) -> true)
        );
        MinecraftForge.EVENT_BUS.register(this);
        MultiForgeEngine.get();
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(MultiForgeCommand.build());
    }

    @SubscribeEvent
    public void onServerStopping(FMLServerStoppingEvent event) {
        MultiForgeEngine.shutdown();
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        if (event.getWorld() instanceof ServerWorld) {
            MultiForgeHooks.forgetServerWorld((ServerWorld) event.getWorld());
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            this.tickStartNs = System.nanoTime();
        } else if (event.phase == TickEvent.Phase.END && this.tickStartNs != 0L) {
            double ms = (double) (System.nanoTime() - this.tickStartNs) / 1_000_000.0;
            MultiForgeEngine.get().metrics().recordTickMs(ms);
        }
    }
}
