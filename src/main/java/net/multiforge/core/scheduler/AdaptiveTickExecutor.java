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
    private static final ThreadLocal<AtomicBoolean> ABANDONED = new ThreadLocal<>();

    private final MultiForgeConfig config;
    private final AdaptiveRegionTree regionTree;
    private final TickMetrics metrics;
    private final ExecutorService regionPool;
    private final ExecutorService computePool;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong lastErrorLogMs = new AtomicLong(0L);

    public AdaptiveTickExecutor(MultiForgeConfig config, AdaptiveRegionTree regionTree, TickMetrics metrics) {
        this.config = config;
        this.regionTree = regionTree;
        this.metrics = metrics;

        int maxRegions = config.effectiveMaxRegions();
        int computeThreads = config.effectiveComputeThreads();

        this.regionPool = fixedPool(maxRegions, 60L, "MultiForge-Region-");
        this.computePool = fixedPool(computeThreads, 30L, "MultiForge-Compute-");
    }

    /** Applies thread counts changed in the config since the pools were created. */
    public void resizePools() {
        resize((ThreadPoolExecutor) this.regionPool, this.config.effectiveMaxRegions());
        resize((ThreadPoolExecutor) this.computePool, this.config.effectiveComputeThreads());
    }

    private static void resize(ThreadPoolExecutor pool, int threads) {
        // The core size may never exceed the maximum, not even between the two calls.
        if (threads > pool.getMaximumPoolSize()) {
            pool.setMaximumPoolSize(threads);
            pool.setCorePoolSize(threads);
        } else {
            pool.setCorePoolSize(threads);
            pool.setMaximumPoolSize(threads);
        }
    }

    /**
     * A ThreadPoolExecutor with an unbounded queue never grows past its core size, so the
     * core size has to be the real thread count; idle threads are still allowed to exit.
     */
    private static ThreadPoolExecutor fixedPool(int threads, long keepAliveSeconds, String prefix) {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
            threads,
            threads,
            keepAliveSeconds, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            namedFactory(prefix)
        );
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /**
     * Wraps a main-thread task pump so that it only runs once the dispatch has been waiting for
     * {@code millis}. Pending tasks can change the world under workers that are reading it, so
     * they are served only when a worker is probably blocked waiting for the server thread.
     * Create a new wrapper for every dispatch.
     */
    public static BooleanSupplier afterStall(BooleanSupplier pump, long millis) {
        long notBefore = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        return () -> System.nanoTime() - notBefore >= 0L && pump.getAsBoolean();
    }

    public static boolean isWorkerThread() {
        return WORKER_FLAG.get();
    }

    /**
     * True inside a worker task whose dispatcher has stopped waiting for it. Long loops must
     * check this and return, because the server thread is mutating the world again.
     */
    public static boolean isCancelled() {
        AtomicBoolean flag = ABANDONED.get();
        return flag != null && flag.get();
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
        return tickRegions(this.regionTree.getRegions(), regionTickTask, activeChunkEstimator, mainThreadTaskPump);
    }

    /** Same as {@link #tickAllRegions} for the leaves of another tree. */
    public double tickRegions(
        List<AdaptiveRegionTree.Region> regions,
        Consumer<AdaptiveRegionTree.Region> regionTickTask,
        ToLongFunction<AdaptiveRegionTree.Region> activeChunkEstimator,
        BooleanSupplier mainThreadTaskPump
    ) {
        int count = regions.size();
        CountDownLatch latch = new CountDownLatch(count);
        AtomicBoolean abandoned = new AtomicBoolean(false);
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
                ABANDONED.set(abandoned);
                try {
                    regionTickTask.accept(r);
                } catch (Throwable t) {
                    handleWorkerException("Region#" + r.id + " tick", t);
                } finally {
                    ABANDONED.remove();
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

        if (!awaitWithPump(latch, mainThreadTaskPump, "tickAllRegions")) {
            abandoned.set(true);
        }
        return maxMs[0];
    }

    /**
     * Runs the slices on the compute pool.
     *
     * @return true only if every slice finished normally; on false the output is incomplete
     */
    public boolean runParallelSlices(int sliceCount, IntConsumer sliceTask, BooleanSupplier mainThreadTaskPump) {
        if (sliceCount <= 1) {
            for (int i = 0; i < sliceCount; i++) {
                sliceTask.accept(i);
            }
            return true;
        }
        CountDownLatch latch = new CountDownLatch(sliceCount);
        AtomicBoolean failed = new AtomicBoolean(false);
        AtomicBoolean abandoned = new AtomicBoolean(false);
        for (int i = 0; i < sliceCount; i++) {
            final int slice = i;
            this.computePool.execute(() -> {
                ABANDONED.set(abandoned);
                try {
                    sliceTask.accept(slice);
                } catch (Throwable t) {
                    failed.set(true);
                    handleWorkerException("Compute slice " + slice, t);
                } finally {
                    ABANDONED.remove();
                    latch.countDown();
                }
            });
        }
        boolean finished = awaitWithPump(latch, mainThreadTaskPump, "runParallelSlices");
        if (!finished) {
            abandoned.set(true);
        }
        return finished && !failed.get();
    }

    private boolean awaitWithPump(CountDownLatch latch, BooleanSupplier mainThreadTaskPump, String opName) {
        long timeoutNs = TimeUnit.MILLISECONDS.toNanos(Math.max(1000L, config.regionTimeoutMs));
        long deadline = System.nanoTime() + timeoutNs;
        try {
            if (mainThreadTaskPump == null) {
                if (!latch.await(timeoutNs, TimeUnit.NANOSECONDS)) {
                    onTimeout(opName, latch.getCount());
                    return false;
                }
                return true;
            }
            while (latch.getCount() > 0L) {
                if (System.nanoTime() >= deadline) {
                    onTimeout(opName, latch.getCount());
                    return false;
                }
                if (!mainThreadTaskPump.getAsBoolean()) {
                    if (latch.await(250L, TimeUnit.MICROSECONDS)) {
                        return true;
                    }
                }
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void onTimeout(String opName, long remaining) {
        if (metrics != null) {
            metrics.incTimeoutTrips();
        }
        LOGGER.error("[MultiForge] Circuit breaker tripped during {} ({} tasks still pending after {} ms); resuming main thread to avoid Watchdog hang!",
            opName, remaining, config.regionTimeoutMs);
    }

    /** Counts a worker failure and logs it at most once every five seconds. */
    public void handleWorkerException(String context, Throwable t) {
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
