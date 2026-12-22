import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import net.multiforge.core.MultiForgeConfig;
import net.multiforge.core.compute.ComputeBackend;
import net.multiforge.core.compute.JavaParallelBackend;
import net.multiforge.core.metrics.TickMetrics;
import net.multiforge.core.region.AdaptiveRegionTree;
import net.multiforge.core.scheduler.AdaptiveTickExecutor;

/**
 * Standalone unit tests for MultiForge core subsystems (Config, RegionTree, TickExecutor,
 * TickMetrics, JavaParallelBackend, and PanamaCpuBackend when preview native access is active).
 */
public final class MultiForgeUnitTest {

    public static void main(String[] args) throws Exception {
        System.out.println("=== MultiForge Unit Tests (Java " + System.getProperty("java.version") + ") ===");
        testConfigTomlRoundTrip();
        testRegionTreeSplitMerge();
        testExecutorPumpAndIsolation();
        testPoolsReachConfiguredSize();
        testPoolsResize();
        testMetricsWindow();
        testPumpWaitsForAStall();
        testLoadSplit();
        testRegionLimitHolds();
        testAbandonedWorkIsCancelled();
        testComputeBackends();
        System.out.println("ALL_UNIT_TESTS_PASSED");
    }

    private static void testConfigTomlRoundTrip() throws Exception {
        Path tmp = Files.createTempFile("multiforge-cfg-", ".toml");
        try {
            MultiForgeConfig cfg = new MultiForgeConfig();
            cfg.entityParallelThreshold = 96;
            cfg.parallelMobTicking = true;
            cfg.maxRegions = 12;
            cfg.entityDenylist = "minecraft:player,minecraft:villager,minecraft:iron_golem";
            Files.write(tmp, cfg.toToml().getBytes("UTF-8"));

            MultiForgeConfig loaded = MultiForgeConfig.loadOrCreate(tmp);
            assertTrue(loaded.entityParallelThreshold == 96, "entityParallelThreshold mismatch");
            assertTrue(loaded.parallelMobTicking, "parallelMobTicking mismatch");
            assertTrue(loaded.effectiveMaxRegions() == 12, "maxRegions mismatch");
            assertTrue(loaded.isEntityDenylisted("minecraft:iron_golem"), "denylist missing iron_golem");
            assertTrue(!loaded.isEntityDenylisted("minecraft:tnt"), "denylist shouldn't contain tnt");

            byte[] handWritten = "# my note\n[general]\nenabled = false\n".getBytes("UTF-8");
            Files.write(tmp, handWritten);
            assertTrue(!MultiForgeConfig.loadOrCreate(tmp).enabled, "enabled=false not read");
            assertTrue(Arrays.equals(handWritten, Files.readAllBytes(tmp)), "existing config file was rewritten");
            MultiForgeConfig bad = new MultiForgeConfig();
            bad.applyToml("[regions]\nsplitMsptThreshold = 20\nmergeMsptThreshold = 40\n");
            assertTrue(bad.mergeMsptThreshold < bad.splitMsptThreshold, "merge threshold must stay below split");
            bad.applyToml("[regions]\nsplitMsptThreshold = NaN\n");
            assertTrue(bad.splitMsptThreshold > 0.0, "NaN split threshold accepted");
            System.out.println("[PASS] testConfigTomlRoundTrip");
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void testRegionTreeSplitMerge() {
        MultiForgeConfig cfg = new MultiForgeConfig();
        cfg.initialRegions = 4;
        cfg.maxRegions = 8;
        cfg.splitMsptThreshold = 30.0;
        cfg.mergeMsptThreshold = 10.0;
        cfg.hysteresisTicks = 2;

        AdaptiveRegionTree tree = new AdaptiveRegionTree(cfg);
        assertTrue(tree.getRegions().size() == 4, "Expected 4 initial quadrants");

        AdaptiveRegionTree.Region ne = tree.findRegion(5, 5);
        assertTrue(ne.containsChunk(5, 5), "NE must contain (5,5)");
        assertTrue(ne.isInteriorChunk(5, 5), "(5,5) must be interior to NE");
        assertTrue(!ne.isInteriorChunk(0, 5), "(0,5) must be border chunk of NE");
        ne.recordTickSample(50.0, 100);
        ne.recordTickSample(50.0, 100);
        tree.rebalanceAuto();
        tree.rebalanceAuto();
        assertTrue(tree.getRegions().size() > 4, "Hot region should have auto-split, size=" + tree.getRegions().size());

        // Cool all regions and confirm merge back toward 4
        for (int t = 0; t < 30; t++) {
            for (AdaptiveRegionTree.Region r : tree.getRegions()) {
                r.recordTickSample(1.0, 1);
            }
            tree.rebalanceAuto();
        }
        assertTrue(tree.getRegions().size() == 4, "Cold regions should merge back to 4, got " + tree.getRegions().size());
        System.out.println("[PASS] testRegionTreeSplitMerge");
    }

    private static void testExecutorPumpAndIsolation() {
        MultiForgeConfig cfg = new MultiForgeConfig();
        cfg.regionTimeoutMs = 1500L;
        TickMetrics metrics = new TickMetrics();
        AdaptiveRegionTree tree = new AdaptiveRegionTree(cfg);

        try (AdaptiveTickExecutor exec = new AdaptiveTickExecutor(cfg, tree, metrics)) {
            assertTrue(!AdaptiveTickExecutor.isWorkerThread(), "Main thread must not be flagged as worker");

            // Test main-thread pump prevents deadlock when worker waits on main-thread task
            ConcurrentHashMap<Integer, Boolean> seen = new ConcurrentHashMap<>();
            java.util.concurrent.ConcurrentLinkedQueue<Runnable> mainQueue = new java.util.concurrent.ConcurrentLinkedQueue<>();
            BooleanSupplier pump = () -> {
                Runnable r = mainQueue.poll();
                if (r != null) {
                    r.run();
                    return true;
                }
                return false;
            };

            exec.tickAllRegions(
                region -> {
                    assertTrue(AdaptiveTickExecutor.isWorkerThread(), "Worker thread must have WORKER_FLAG=true");
                    java.util.concurrent.CompletableFuture<Boolean> fut = new java.util.concurrent.CompletableFuture<>();
                    mainQueue.add(() -> fut.complete(Boolean.TRUE));
                    Boolean ok = fut.join();
                    seen.put(region.id, ok);
                    if (region.id == 1) {
                        throw new RuntimeException("Simulated mod entity tick failure");
                    }
                },
                region -> 10L,
                pump
            );

            assertTrue(seen.size() == 4, "All 4 regions must complete via main-thread pump");
            assertTrue(metrics.getWorkerErrors() == 1L, "Expected 1 captured worker error, got " + metrics.getWorkerErrors());

            // Test circuit-breaker timeout prevents permanent hang
            AtomicInteger finished = new AtomicInteger(0);
            long t0 = System.nanoTime();
            exec.runParallelSlices(2, slice -> {
                if (slice == 0) {
                    try {
                        Thread.sleep(2500L);
                    } catch (InterruptedException ignored) {
                    }
                }
                finished.incrementAndGet();
            }, null);
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue(elapsedMs < 2300L, "Circuit breaker should return near 1500ms, took " + elapsedMs + "ms");
            assertTrue(metrics.getTimeoutTrips() >= 1L, "Timeout trip metric should increment");
            System.out.println("[PASS] testExecutorPumpAndIsolation (timeoutMs=" + elapsedMs + ")");
        }
    }

    private static void testPoolsReachConfiguredSize() {
        MultiForgeConfig cfg = new MultiForgeConfig();
        cfg.computeWorkerThreads = 12;
        TickMetrics metrics = new TickMetrics();
        try (AdaptiveTickExecutor exec = new AdaptiveTickExecutor(cfg, new AdaptiveRegionTree(cfg), metrics)) {
            // Every slice blocks until all 12 are running, which only works with 12 live threads.
            java.util.concurrent.CountDownLatch all = new java.util.concurrent.CountDownLatch(12);
            AtomicInteger met = new AtomicInteger();
            exec.runParallelSlices(12, slice -> {
                all.countDown();
                try {
                    if (all.await(2L, java.util.concurrent.TimeUnit.SECONDS)) {
                        met.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, null);
            assertTrue(met.get() == 12, "Compute pool ran fewer than 12 threads at once (" + met.get() + " slices met)");
            assertTrue(exec.runParallelSlices(4, slice -> { }, null), "successful slices reported as failed");
            assertTrue(!exec.runParallelSlices(4, slice -> {
                if (slice == 2) {
                    throw new IllegalStateException("Simulated slice failure");
                }
            }, null), "failed slice reported as success");
            System.out.println("[PASS] testPoolsReachConfiguredSize");
        }
    }

    private static void testPoolsResize() {
        MultiForgeConfig cfg = new MultiForgeConfig();
        cfg.computeWorkerThreads = 4;
        try (AdaptiveTickExecutor exec = new AdaptiveTickExecutor(cfg, new AdaptiveRegionTree(cfg), new TickMetrics())) {
            java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor) exec.computePool();
            for (int threads : new int[] { 9, 2, 6 }) {
                cfg.computeWorkerThreads = threads;
                exec.resizePools();
                assertTrue(pool.getCorePoolSize() == threads && pool.getMaximumPoolSize() == threads,
                    "compute pool did not resize to " + threads);
            }
            assertTrue(exec.runParallelSlices(6, slice -> { }, null), "pool unusable after resizing");
            System.out.println("[PASS] testPoolsResize");
        }
    }

    private static void testAbandonedWorkIsCancelled() throws Exception {
        MultiForgeConfig cfg = new MultiForgeConfig();
        cfg.regionTimeoutMs = 1000L;
        try (AdaptiveTickExecutor exec = new AdaptiveTickExecutor(cfg, new AdaptiveRegionTree(cfg), new TickMetrics())) {
            java.util.concurrent.CountDownLatch sawCancel = new java.util.concurrent.CountDownLatch(2);
            exec.runParallelSlices(2, slice -> {
                long end = System.nanoTime() + 3_000_000_000L;
                while (System.nanoTime() < end) {
                    if (AdaptiveTickExecutor.isCancelled()) {
                        sawCancel.countDown();
                        return;
                    }
                    Thread.yield();
                }
            }, null);
            assertTrue(sawCancel.await(1L, java.util.concurrent.TimeUnit.SECONDS), "abandoned slices were not cancelled");
            System.out.println("[PASS] testAbandonedWorkIsCancelled");
        }
    }

    private static void testRegionLimitHolds() {
        MultiForgeConfig cfg = new MultiForgeConfig();
        cfg.maxRegions = 5;
        cfg.hysteresisTicks = 1;
        AdaptiveRegionTree tree = new AdaptiveRegionTree(cfg);
        for (int t = 0; t < 5; t++) {
            for (AdaptiveRegionTree.Region r : tree.getRegions()) {
                r.recordTickSample(100.0, 500);
            }
            tree.rebalanceAuto();
            assertTrue(tree.getRegions().size() <= 5, "maxRegions exceeded: " + tree.getRegions().size());
        }
        System.out.println("[PASS] testRegionLimitHolds");
    }

    private static void testLoadSplit() {
        MultiForgeConfig cfg = new MultiForgeConfig();
        cfg.maxRegions = 8;
        AdaptiveRegionTree tree = new AdaptiveRegionTree(cfg);
        int[] cx = new int[100];
        int[] cz = new int[100];
        for (int i = 0; i < 100; i++) {
            cx[i] = i < 50 ? 10 : 40;
            cz[i] = 10;
        }
        assertTrue(tree.splitByLoad(tree.findRegion(10, 10), cx, cz, 32), "two clusters in one region were not split");
        AdaptiveRegionTree.Region left = tree.findRegion(10, 10);
        AdaptiveRegionTree.Region right = tree.findRegion(40, 10);
        assertTrue(left != right, "clusters ended up in the same region");
        assertTrue(left.isInteriorChunk(10, 10) && right.isInteriorChunk(40, 10), "clusters landed on the border");

        Arrays.fill(cx, 100);
        Arrays.fill(cz, 100);
        assertTrue(!tree.splitByLoad(tree.findRegion(100, 100), cx, cz, 32), "a single-chunk stack cannot be split");
        System.out.println("[PASS] testLoadSplit");
    }

    private static void testPumpWaitsForAStall() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        BooleanSupplier pump = AdaptiveTickExecutor.afterStall(() -> {
            calls.incrementAndGet();
            return true;
        }, 200L);
        assertTrue(!pump.getAsBoolean() && calls.get() == 0, "pump ran before the dispatch stalled");
        Thread.sleep(250L);
        assertTrue(pump.getAsBoolean() && calls.get() == 1, "pump did not run after the stall");
        System.out.println("[PASS] testPumpWaitsForAStall");
    }

    private static void testMetricsWindow() {
        TickMetrics m = new TickMetrics();
        for (int i = 0; i < 100; i++) {
            m.recordTickMs(10.0);
        }
        TickMetrics.Snapshot s = m.snapshot();
        assertTrue(Math.abs(s.avg5sMs - 10.0) < 0.01, "avg5sMs should be 10.0");
        assertTrue(Math.abs(s.tps - 20.0) < 0.01, "TPS should be 20.0");
        m.addParallelEntityTicks(1L);
        m.addSequentialEntityTicks(3L);
        assertTrue(Math.abs(m.parallelEntityShare() - 25.0) < 0.001, "parallel share should be 25%");
        m.incWorkerErrors();
        m.reset();
        assertTrue(m.getWorkerErrors() == 0L && m.snapshot().totalTicks == 0L, "reset left data behind");
        System.out.println("[PASS] testMetricsWindow");
    }

    private static void testComputeBackends() throws Exception {
        int gx = 64, gy = 64, gz = 64;
        byte[] grid = new byte[gx * gy * gz];
        Arrays.fill(grid, 0, 32 * gz * gx, (byte) 6);

        int count = 256;
        float[] px = new float[count];
        float[] py = new float[count];
        float[] pz = new float[count];
        float[] rad = new float[count];
        for (int i = 0; i < count; i++) {
            px[i] = 16.0f + (i & 31);
            py[i] = 33.0f;
            pz[i] = 16.0f + ((i >> 5) & 31);
            rad[i] = 4.0f;
        }
        byte[] outJava = new byte[grid.length];

        MultiForgeConfig cfg = new MultiForgeConfig();
        try (AdaptiveTickExecutor exec = new AdaptiveTickExecutor(cfg, new AdaptiveRegionTree(cfg), new TickMetrics())) {
            JavaParallelBackend javaBackend = new JavaParallelBackend(exec.computePool());
            long t0 = System.nanoTime();
            int hitsJava = javaBackend.raymarchExplosions(grid, gx, gy, gz, px, py, pz, rad, count, outJava, cfg.effectiveComputeThreads());
            double javaMs = (System.nanoTime() - t0) / 1_000_000.0;
            assertTrue(hitsJava > 1000, "JavaParallelBackend destroyed too few blocks: " + hitsJava);
            System.out.println(String.format("[PASS] JavaParallelBackend: %d blocks destroyed in %.2f ms", hitsJava, javaMs));

            // Test Java 21 PanamaCpuBackend if available in current JVM invocation
            String propLib = System.getProperty("multiforge.native.lib", "");
            Path nativeLib = propLib.isEmpty()
                ? Paths.get("build/classes/natives/linux-x86_64/libmultiforge_native.so")
                : Paths.get(propLib);
            if (!Files.isRegularFile(nativeLib)) {
                nativeLib = Paths.get("natives/linux-x86_64/libmultiforge_native.so");
            }
            if (Files.isRegularFile(nativeLib)) {
                try {
                    Class<?> cls = Class.forName("net.multiforge.core.compute.PanamaCpuBackend");
                    ComputeBackend panama = (ComputeBackend) cls.getConstructor(Path.class).newInstance(nativeLib);
                    try (ComputeBackend p = panama) {
                        byte[] outNative = new byte[grid.length];
                        long t1 = System.nanoTime();
                        int hitsNative = p.raymarchExplosions(grid, gx, gy, gz, px, py, pz, rad, count, outNative, cfg.effectiveComputeThreads());
                        double nativeMs = (System.nanoTime() - t1) / 1_000_000.0;
                        assertTrue(hitsNative == hitsJava, "Native hits (" + hitsNative + ") != Java hits (" + hitsJava + ")");
                        assertTrue(Arrays.equals(outNative, outJava), "Native destroyed mask differs from Java mask!");

                        // Also test entity physics SoA and distanceSq (y=0..31 are solid, 32+ is air)
                        float[] epx = {10f, 20f}, epy = {32.2f, 50f}, epz = {10f, 20f};
                        float[] evx = {0.1f, 0f}, evy = {-0.5f, 0f}, evz = {0f, 0.1f};
                        byte[] og = new byte[2];
                        p.stepEntityPhysicsSoA(grid, gx, gy, gz, epx, epy, epz, evx, evy, evz, og, 2, 2);
                        assertTrue(og[0] == 1 && og[1] == 0, "Expected entity 0 onGround=1, entity 1 onGround=0 (got " + og[0] + "," + og[1] + ")");

                        float[] dist = new float[2];
                        p.batchDistanceSq(0f, 0f, 0f, new float[]{3f, 1f}, new float[]{4f, 2f}, new float[]{0f, 2f}, dist, 2, 2);
                        assertTrue(Math.abs(dist[0] - 25.0f) < 1e-4 && Math.abs(dist[1] - 9.0f) < 1e-4, "distSq mismatch");

                        System.out.println(String.format("[PASS] PanamaCpuBackend (%s): %d blocks destroyed in %.2f ms (parity 100%%)", p.name(), hitsNative, nativeMs));
                    }
                } catch (AssertionError ae) {
                    throw ae;
                } catch (Throwable t) {
                    Throwable c = t.getCause() != null ? t.getCause() : t;
                    System.out.println("[INFO] PanamaCpuBackend skipped in this JVM mode (" + c.getClass().getSimpleName() + ": " + c.getMessage() + ")");
                }
            }
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("ASSERTION FAILED: " + msg);
        }
    }
}
