package net.multiforge.forge;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import net.minecraft.entity.Entity;
import net.minecraft.entity.MobEntity;
import net.minecraft.entity.item.ExperienceOrbEntity;
import net.minecraft.entity.item.ItemEntity;
import net.minecraft.entity.item.TNTEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.multiforge.core.MultiForgeConfig;
import net.multiforge.core.compute.ComputeBackend;
import net.multiforge.core.compute.JavaParallelBackend;
import net.multiforge.core.metrics.TickMetrics;
import net.multiforge.core.region.AdaptiveRegionTree;
import net.multiforge.core.scheduler.AdaptiveTickExecutor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Singleton coordinator for MultiForge 1.16.5 configuration, region tree,
 * thread pools, compute backend, and telemetry metrics.
 */
public final class MultiForgeEngine {

    public static final String VERSION = readVersion();
    private static final Logger LOGGER = LogManager.getLogger("MultiForge");
    private static final Path CONFIG_PATH = Paths.get("config", "multiforge.toml");
    private static volatile MultiForgeEngine INSTANCE;

    private final MultiForgeConfig config;
    private final TickMetrics metrics;
    private final AdaptiveRegionTree regionTree;
    private final AdaptiveTickExecutor executor;
    private final ComputeBackend computeBackend;

    private static String readVersion() {
        try (InputStream in = MultiForgeEngine.class.getResourceAsStream("/multiforge.version")) {
            if (in != null) {
                String line = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)).readLine();
                if (line != null) {
                    return line.trim();
                }
            }
        } catch (IOException ignored) {
        }
        return "dev";
    }

    private MultiForgeEngine() {
        this.config = MultiForgeConfig.loadOrCreate(CONFIG_PATH);
        this.metrics = new TickMetrics();
        this.regionTree = new AdaptiveRegionTree(this.config);
        this.executor = new AdaptiveTickExecutor(this.config, this.regionTree, this.metrics);
        this.computeBackend = loadBackend();
        LOGGER.info(
            "[MultiForge] v{} initialized | Java={} | Regions={} (max={}) | ComputeThreads={} | BgThreads={} | Backend={} | RegionEntities={} | ParallelExplosions={}",
            VERSION,
            System.getProperty("java.version"),
            this.config.initialRegions,
            this.config.effectiveMaxRegions(),
            this.config.effectiveComputeThreads(),
            this.config.effectiveBackgroundThreads(),
            this.computeBackend.name(),
            this.config.regionParallelEntities,
            this.config.parallelExplosions
        );
    }

    public static MultiForgeEngine get() {
        MultiForgeEngine inst = INSTANCE;
        if (inst != null) {
            return inst;
        }
        synchronized (MultiForgeEngine.class) {
            inst = INSTANCE;
            if (inst != null) {
                return inst;
            }
            inst = new MultiForgeEngine();
            INSTANCE = inst;
            return inst;
        }
    }

    public static void shutdown() {
        synchronized (MultiForgeEngine.class) {
            MultiForgeEngine inst = INSTANCE;
            if (inst != null) {
                LOGGER.info("[MultiForge] Shutting down worker pools (ticks={}, parallelEntities={}, parallelExplosions={}, chunkFastPathHits={}, workerErrors={})",
                    inst.metrics.snapshot().totalTicks,
                    inst.metrics.getParallelEntityTicks(),
                    inst.metrics.getParallelExplosions(),
                    inst.metrics.getChunkFastPathHits(),
                    inst.metrics.getWorkerErrors());
                inst.executor.close();
                inst.computeBackend.close();
                INSTANCE = null;
            }
        }
    }

    public void reloadConfig() {
        this.config.reloadFrom(CONFIG_PATH);
        this.executor.resizePools();
        LOGGER.info("[MultiForge] Reloaded config/multiforge.toml (enabled={}, regionParallelEntities={}, threshold={}, parallelExplosions={})",
            this.config.enabled, this.config.regionParallelEntities, this.config.entityParallelThreshold, this.config.parallelExplosions);
    }

    public boolean shouldParallelizeExplosion(World world, float radius) {
        return this.config.enabled && this.config.parallelExplosions && !world.field_72995_K && radius >= 2.0f;
    }

    public boolean isRegionParallelEligible(Entity entity) {
        if (!this.config.enabled || !this.config.regionParallelEntities || entity == null || entity.field_70128_L) {
            return false;
        }
        if (entity instanceof PlayerEntity) {
            return false;
        }
        // Ticking a vehicle also ticks its riders, which may be players or other unsafe entities.
        if (entity.func_184218_aH() || entity.func_184207_aI()) {
            return false;
        }
        // Only tick non-world-mutating physics entities off-thread:
        // TNT countdown ticks (fuse > 2) run in parallel; fuse <= 2 explodes on Server thread
        // (where ExplosionMixin parallelizes the raymarch) to keep ChunkHolder block-dirty sets thread-safe.
        if (entity instanceof TNTEntity) {
            return ((TNTEntity) entity).func_184536_l() > 2 && !isDenylisted(entity);
        }
        boolean safeType = (entity instanceof ItemEntity) || (entity instanceof ExperienceOrbEntity);

        if (!safeType) {
            if (!this.config.parallelMobTicking || !(entity instanceof MobEntity)) {
                return false;
            }
        }
        return !isDenylisted(entity);
    }

    private boolean isDenylisted(Entity entity) {
        ResourceLocation key = entity.func_200600_R().getRegistryName();
        return key != null && this.config.isEntityDenylisted(key.toString());
    }

    private ComputeBackend loadBackend() {
        if (this.config.nativeBackendEnabled && isLinuxX64() && isJava21OrNewer()) {
            Path nativePath = resolveNativeLibrary();
            if (nativePath != null) {
                try {
                    Class<?> cls = loadJava21PanamaClass();
                    Constructor<?> ctor = cls.getConstructor(Path.class);
                    return (ComputeBackend) ctor.newInstance(nativePath);
                } catch (Throwable t) {
                    Throwable cause = t.getCause() != null ? t.getCause() : t;
                    LOGGER.info("[MultiForge] Native Panama-CPU-AVX2 unavailable ({}); using Java-Parallel-CPU backend.",
                        cause.getClass().getSimpleName() + ": " + cause.getMessage());
                }
            }
        }
        return new JavaParallelBackend(this.executor.computePool());
    }

    private static Class<?> loadJava21PanamaClass() throws Throwable {
        String binName = "net.multiforge.core.compute.PanamaCpuBackend";
        try {
            return Class.forName(binName);
        } catch (ClassNotFoundException ignored) {
            // ModLauncher's TransformingClassLoader does not perform Multi-Release JAR lookup on META-INF/versions/21/
            String resPath = "/META-INF/versions/21/net/multiforge/core/compute/PanamaCpuBackend.class";
            try (InputStream in = MultiForgeEngine.class.getResourceAsStream(resPath)) {
                if (in == null) {
                    throw new ClassNotFoundException(binName + " (not found at " + resPath + ")");
                }
                byte[] bytes = readFully(in);
                ClassLoader parent = MultiForgeEngine.class.getClassLoader();
                ClassLoader mrLoader = new ClassLoader(parent) {
                    Class<?> defineFromBytes(String name, byte[] b) {
                        return defineClass(name, b, 0, b.length);
                    }
                };
                try {
                    java.lang.reflect.Method m = mrLoader.getClass().getDeclaredMethod("defineFromBytes", String.class, byte[].class);
                    m.setAccessible(true);
                    return (Class<?>) m.invoke(mrLoader, binName, bytes);
                } catch (Throwable t) {
                    throw t.getCause() != null ? t.getCause() : t;
                }
            }
        }
    }

    /** InputStream.readAllBytes does not exist on Java 8. */
    private static byte[] readFully(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static Path resolveNativeLibrary() {
        String libName = "libmultiforge_native.so";
        Path[] candidates = new Path[] {
            Paths.get(libName),
            Paths.get("natives", libName),
            Paths.get("natives", "linux-x86_64", libName)
        };
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                return p.toAbsolutePath();
            }
        }
        try (InputStream in = MultiForgeEngine.class.getResourceAsStream("/natives/linux-x86_64/" + libName)) {
            if (in != null) {
                Path tmpDir = Files.createTempDirectory("multiforge-native-");
                Path out = tmpDir.resolve(libName);
                Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                out.toFile().deleteOnExit();
                tmpDir.toFile().deleteOnExit();
                return out;
            }
        } catch (IOException e) {
            LOGGER.warn("[MultiForge] Failed to extract embedded native library: {}", e.getMessage());
        }
        return null;
    }

    private static boolean isLinuxX64() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String arch = System.getProperty("os.arch", "").toLowerCase();
        return os.contains("linux") && (arch.contains("amd64") || arch.contains("x86_64"));
    }

    private static boolean isJava21OrNewer() {
        String ver = System.getProperty("java.specification.version", "11");
        try {
            if (ver.startsWith("1.")) {
                ver = ver.substring(2);
            }
            int dot = ver.indexOf('.');
            if (dot > 0) {
                ver = ver.substring(0, dot);
            }
            return Integer.parseInt(ver) >= 21;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public MultiForgeConfig config() {
        return this.config;
    }

    public TickMetrics metrics() {
        return this.metrics;
    }

    /** Each dimension partitions its own entities, so hot spots do not interfere. */
    public AdaptiveRegionTree newRegionTree() {
        return new AdaptiveRegionTree(this.config);
    }

    public AdaptiveTickExecutor executor() {
        return this.executor;
    }

    public ComputeBackend computeBackend() {
        return this.computeBackend;
    }
}
