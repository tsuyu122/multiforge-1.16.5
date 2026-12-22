package net.multiforge.forge;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.world.level.Explosion;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkConstants;
import net.multiforge.modern.ModernCommands;
import net.multiforge.modern.ModernEngine;

/** Server-only entrypoint for Forge 1.20.1. */
@Mod("multiforge")
public final class MultiForgeMod {

    public MultiForgeMod() {
        // Clients do not need the mod to join.
        ModLoadingContext.get().registerExtensionPoint(IExtensionPoint.DisplayTest.class,
            () -> new IExtensionPoint.DisplayTest(() -> NetworkConstants.IGNORESERVERONLY, (remote, fromServer) -> true));
        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        ModernCommands.register(event.getDispatcher(), MultiForgeMod::reply, (level, at, radius) ->
            new Explosion(level, null, null, null, at.x, at.y, at.z, radius, false, Explosion.BlockInteraction.DESTROY));
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        ModernEngine.shutdown();
    }
}
