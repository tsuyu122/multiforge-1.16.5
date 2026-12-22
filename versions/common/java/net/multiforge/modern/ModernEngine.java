package net.multiforge.modern;

import java.nio.file.Paths;
import net.multiforge.core.MultiForgeConfig;
import net.multiforge.core.metrics.TickMetrics;
import net.multiforge.core.region.AdaptiveRegionTree;
import net.multiforge.core.scheduler.AdaptiveTickExecutor;

/** Settings, metrics and worker pool shared by the 1.18+ builds. */
public final class ModernEngine {

    private static ModernEngine instance;

    private final ModernSettings settings;
    private final TickMetrics metrics = new TickMetrics();
    private final AdaptiveTickExecutor executor;
    private final int threads;

    private ModernEngine() {
        this.settings = ModernSettings.load(Paths.get("config", "multiforge.properties"));
        MultiForgeConfig config = new MultiForgeConfig();
        config.computeWorkerThreads = settings.computeThreads;
        config.regionTimeoutMs = settings.timeoutMs;
        this.threads = config.effectiveComputeThreads();
        this.executor = new AdaptiveTickExecutor(config, new AdaptiveRegionTree(config), metrics);
    }

    public static synchronized ModernEngine get() {
        if (instance == null) {
            instance = new ModernEngine();
        }
        return instance;
    }

    /** Stops the workers; the next {@link #get()} rereads the settings. */
    public static synchronized void shutdown() {
        if (instance != null) {
            instance.executor.close();
            instance = null;
        }
    }

    public ModernSettings settings() {
        return settings;
    }

    public TickMetrics metrics() {
        return metrics;
    }

    public AdaptiveTickExecutor executor() {
        return executor;
    }

    public int threads() {
        return threads;
    }
}
