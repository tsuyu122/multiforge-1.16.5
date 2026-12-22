package net.multiforge.neoforge;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.multiforge.modern.ModernCommands;
import net.multiforge.modern.ModernEngine;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

/** Server-only entrypoint for NeoForge 1.21.1. Clients do not need the mod to join. */
@Mod("multiforge")
public final class MultiForgeMod {

    public MultiForgeMod() {
        NeoForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        ModernCommands.register(event.getDispatcher(), MultiForgeMod::reply);
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        ModernEngine.shutdown();
    }
}
