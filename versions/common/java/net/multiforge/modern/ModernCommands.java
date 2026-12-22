package net.multiforge.modern;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import java.util.function.BiConsumer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.phys.Vec3;
import net.multiforge.core.metrics.TickMetrics;

/**
 * {@code /multiforge} for the 1.18+ builds. Chat feedback is passed in because
 * {@code sendSuccess} changed signature between Minecraft versions.
 */
public final class ModernCommands {

    private ModernCommands() {
    }

    /** Builds a throwaway explosion; constructors differ between Minecraft versions. */
    public interface ExplosionFactory {
        Explosion create(ServerLevel level, Vec3 position, float radius);
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher,
                                BiConsumer<CommandSourceStack, String> reply, ExplosionFactory explosions) {
        dispatcher.register(Commands.literal("multiforge")
            .requires(source -> source.hasPermission(2))
            .executes(ctx -> status(ctx.getSource(), reply))
            .then(Commands.literal("status").executes(ctx -> status(ctx.getSource(), reply)))
            .then(Commands.literal("enable").executes(ctx -> setEnabled(ctx.getSource(), reply, true)))
            .then(Commands.literal("disable").executes(ctx -> setEnabled(ctx.getSource(), reply, false)))
            .then(Commands.literal("config").executes(ctx -> {
                reply.accept(ctx.getSource(), "[MultiForge] " + ModernEngine.get().settings());
                return 1;
            }))
            .then(Commands.literal("bench")
                .executes(ctx -> bench(ctx.getSource(), reply, explosions, 4.0f))
                .then(Commands.argument("radius", FloatArgumentType.floatArg(1.0f, 16.0f))
                    .executes(ctx -> bench(ctx.getSource(), reply, explosions, FloatArgumentType.getFloat(ctx, "radius")))))
            .then(Commands.literal("reset").executes(ctx -> {
                ModernEngine.get().metrics().reset();
                reply.accept(ctx.getSource(), "[MultiForge] Metrics reset");
                return 1;
            }))
            .then(Commands.literal("reload").executes(ctx -> {
                ModernEngine.shutdown();
                ModernEngine.get();
                reply.accept(ctx.getSource(), "[MultiForge] Reloaded config/multiforge.properties");
                return 1;
            })));
    }

    private static int status(CommandSourceStack source, BiConsumer<CommandSourceStack, String> reply) {
        ModernEngine engine = ModernEngine.get();
        TickMetrics m = engine.metrics();
        reply.accept(source, String.format("[MultiForge] Enabled=%s | Threads=%d | ParallelExplosions=%d (avg %.2f ms) | WorkerErrors=%d | TimeoutTrips=%d",
            engine.settings().enabled, engine.threads(), m.getParallelExplosions(), m.averageExplosionMs(),
            m.getWorkerErrors(), m.getTimeoutTrips()));
        return 1;
    }

    private static int bench(CommandSourceStack source, BiConsumer<CommandSourceStack, String> reply,
                             ExplosionFactory explosions, float radius) {
        ServerLevel level = source.getLevel();
        Vec3 at = source.getPosition();
        reply.accept(source, ExplosionBench.run(level, explosions.create(level, at, radius), at.x, at.y, at.z, radius));
        return 1;
    }

    private static int setEnabled(CommandSourceStack source, BiConsumer<CommandSourceStack, String> reply, boolean enabled) {
        ModernEngine.get().settings().enabled = enabled;
        reply.accept(source, "[MultiForge] " + (enabled ? "Enabled" : "Disabled") + " until restart or reload");
        return 1;
    }
}
