package net.multiforge.core.scheduler;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.ToLongFunction;
import net.multiforge.core.MultiForgeConfig;
import net.multiforge.core.metrics.TickMetrics;
import net.multiforge.core.region.AdaptiveRegionTree;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Coordinates parallel execution across MultiForge region and compute pools while
 * pumping main-thread queues and enforcing a timeout circuit breaker so Watchdog
 * deadlocks cannot occur.
 */
public final class AdaptiveTickExecutor implements AutoCloseable {

    private static final Logger LOGGER = LogManager.getLogger("MultiForge");
    private static final ThreadLocal<Boolean> WORKER_FLAG = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private final MultiForgeConfig config;
    private final AdaptiveRegionTree regionTree;
    private final TickMetrics metrics;
    private final ExecutorService regionPool;
    private final ExecutorService computePool;
    private final ExecutorService memoryPool;
    private final ExecutorService terrainPool;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong lastErrorLogMs = new AtomicLong(0L);

    public AdaptiveTickExecutor(MultiForgeConfig config, AdaptiveRegionTree regionTree, TickMetrics metrics) {
        this.config = config;
        this.regionTree = regionTree;
        this.metrics = metrics;

        int maxRegions = config.effectiveMaxRegions();
        int computeThreads = config.effectiveComputeThreads();
        int memThreads = config.effectiveMemoryThreads();
        int terrainThreads = config.effectiveTerrainThreads();

        this.regionPool = new ThreadPoolExecutor(
            Math.min(4, maxRegions),
            maxRegions,
            60L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            namedFactory("MultiForge-Region-")
        );
        this.computePool = new ThreadPoolExecutor(
            Math.min(4, computeThreads),
            computeThreads,
            30L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            namedFactory("MultiForge-Compute-")
        );
        this.memoryPool = new ThreadPoolExecutor(
            0,
            memThreads,
            30L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            namedFactory("MultiForge-Mem-")
        );
        this.terrainPool = new ThreadPoolExecutor(
            0,
            terrainThreads,
            15L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            namedFactory("MultiForge-Terrain-")
        );
    }

    public static boolean isWorkerThread() {
        return WORKER_FLAG.get();
    }

    public double tickAllRegions(
        Consumer<AdaptiveRegionTree.Region> regionTickTask,
        ToLongFunction<AdaptiveRegionTree.Region> activeChunkEstimator
    ) {
        return tickAllRegions(regionTickTask, activeChunkEstimator, null);
    }

    public double tickAllRegions(
        Consumer<AdaptiveRegionTree.Region> regionTickTask,
        ToLongFunction<AdaptiveRegionTree.Region> activeChunkEstimator,
        BooleanSupplier mainThreadTaskPump
    ) {
        List<AdaptiveRegionTree.Region> regions = this.regionTree.getRegions();
        int count = regions.size();
        CountDownLatch latch = new CountDownLatch(count);
        double[] maxMs = new double[] { 0.0 };
        Object lock = new Object();

        for (int i = 0; i < count; i++) {
            AdaptiveRegionTree.Region r = regions.get(i);
            long activeChunks = activeChunkEstimator.applyAsLong(r);
            if (activeChunks <= 0L) {
                r.recordTickSample(0.0, 0L);
                latch.countDown();
                continue;
            }
            this.regionPool.execute(() -> {
                long t0 = System.nanoTime();
                try {
                    regionTickTask.accept(r);
                } catch (Throwable t) {
                    handleWorkerException("Region#" + r.id + " tick", t);
                } finally {
                    double ms = (double) (System.nanoTime() - t0) / 1_000_000.0;
                    r.recordTickSample(ms, activeChunks);
                    synchronized (lock) {
                        if (ms > maxMs[0]) {
                            maxMs[0] = ms;
                        }
                    }
                    latch.countDown();
                }
            });
        }

        awaitWithPump(latch, mainThreadTaskPump, "tickAllRegions");
        return maxMs[0];
    }

    public void runParallelSlices(int sliceCount, IntConsumer sliceTask, BooleanSupplier mainThreadTaskPump) {
        if (sliceCount <= 1) {
            for (int i = 0; i < sliceCount; i++) {
                sliceTask.accept(i);
            }
            return;
        }
        CountDownLatch latch = new CountDownLatch(sliceCount);
        for (int i = 0; i < sliceCount; i++) {
            final int slice = i;
            this.computePool.execute(() -> {
                try {
                    sliceTask.accept(slice);
                } catch (Throwable t) {
                    handleWorkerException("Compute slice " + slice, t);
                } finally {
                    latch.countDown();
                }
            });
        }
        awaitWithPump(latch, mainThreadTaskPump, "runParallelSlices");
    }

    private void awaitWithPump(CountDownLatch latch, BooleanSupplier mainThreadTaskPump, String opName) {
        long timeoutNs = TimeUnit.MILLISECONDS.toNanos(Math.max(1000L, config.regionTimeoutMs));
        long deadline = System.nanoTime() + timeoutNs;
        try {
            if (mainThreadTaskPump == null) {
                if (!latch.await(timeoutNs, TimeUnit.NANOSECONDS)) {
                    onTimeout(opName, latch.getCount());
                }
                return;
            }
            while (latch.getCount() > 0L) {
                if (System.nanoTime() >= deadline) {
                    onTimeout(opName, latch.getCount());
                    return;
                }
                if (!mainThreadTaskPump.getAsBoolean()) {
                    if (latch.await(250L, TimeUnit.MICROSECONDS)) {
                        return;
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void onTimeout(String opName, long remaining) {
        if (metrics != null) {
            metrics.incTimeoutTrips();
        }
        LOGGER.error("[MultiForge] Circuit breaker tripped during {} ({} tasks still pending after {} ms); resuming main thread to avoid Watchdog hang!",
            opName, remaining, config.regionTimeoutMs);
    }

    private void handleWorkerException(String context, Throwable t) {
        if (metrics != null) {
            metrics.incWorkerErrors();
        }
        long now = System.currentTimeMillis();
        long prev = lastErrorLogMs.get();
        if (now - prev >= 5000L && lastErrorLogMs.compareAndSet(prev, now)) {
            LOGGER.error("[MultiForge] Exception in worker (" + context + "):", t);
        }
    }

    public ExecutorService regionPool() {
        return this.regionPool;
    }

    public ExecutorService computePool() {
        return this.computePool;
    }

    public ExecutorService memoryPool() {
        return this.memoryPool;
    }

    public ExecutorService terrainPool() {
        return this.terrainPool;
    }

    private static ThreadFactory namedFactory(String prefix) {
        AtomicInteger idx = new AtomicInteger(1);
        return r -> {
            Runnable wrapped = () -> {
                WORKER_FLAG.set(Boolean.TRUE);
                try {
                    r.run();
                } finally {
                    WORKER_FLAG.set(Boolean.FALSE);
                }
            };
            Thread t = new Thread(wrapped, prefix + idx.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }

    @Override
    public void close() {
        if (this.closed.compareAndSet(false, true)) {
            shutdownPool(this.regionPool);
            shutdownPool(this.computePool);
            shutdownPool(this.memoryPool);
            shutdownPool(this.terrainPool);
        }
    }

    private static void shutdownPool(ExecutorService pool) {
        pool.shutdown();
        try {
            if (!pool.awaitTermination(3L, TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
