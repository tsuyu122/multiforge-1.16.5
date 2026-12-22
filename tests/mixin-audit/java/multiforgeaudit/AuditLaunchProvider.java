package multiforgeaudit;

import cpw.mods.modlauncher.api.ITransformingClassLoader;
import java.util.concurrent.Callable;
import net.minecraftforge.fml.loading.FMLServerLaunchProvider;

/**
 * Test-only ModLauncher target. It loads the classes MultiForge transforms through the real
 * transforming class loader and runs explosions on an in-memory world. It never calls
 * Minecraft's main method, so no EULA is involved and no server is started.
 */
public final class AuditLaunchProvider extends FMLServerLaunchProvider {

    private static final String[] CLASSES = {
        "net.minecraft.world.World",
        "net.minecraft.world.Explosion",
        "net.minecraft.world.server.ServerWorld",
        "net.minecraft.world.server.ServerChunkProvider",
        "net.minecraft.util.Util",
    };

    @Override
    public String name() {
        return "mfaudit";
    }

    @Override
    public Callable<Void> launchService(String[] arguments, ITransformingClassLoader loader) {
        return () -> {
            ClassLoader cl = loader.getInstance();
            try {
                for (String name : CLASSES) {
                    int handlers = 0;
                    for (java.lang.reflect.Method m : Class.forName(name, false, cl).getDeclaredMethods()) {
                        if (m.getName().contains("multiforge$")) {
                            handlers++;
                        }
                    }
                    // A mixin config that was silently skipped leaves the class loadable but untouched.
                    if (handlers == 0) {
                        throw new AssertionError("no MultiForge handler in " + name);
                    }
                    System.out.println("AUDIT " + name + " handlers=" + handlers);
                }
                // The static initializer resolves every SRG field and method used by reflection.
                Class.forName("net.multiforge.forge.MultiForgeHooks", true, cl);
                Class.forName("multiforgeparity.ExplosionParity", true, cl).getMethod("run").invoke(null);
                System.out.println("MIXIN_AUDIT_PASSED");
            } catch (java.lang.reflect.InvocationTargetException e) {
                System.out.println("MIXIN_AUDIT_FAILED: " + e.getCause());
                e.getCause().printStackTrace(System.out);
            } catch (Throwable t) {
                System.out.println("MIXIN_AUDIT_FAILED: " + t);
                t.printStackTrace(System.out);
            }
            return null;
        };
    }
}
