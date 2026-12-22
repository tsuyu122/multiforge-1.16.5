package net.multiforge.bench;

import net.multiforge.core.MultiForgeConfig;
import net.multiforge.core.compute.PanamaCpuBackend;
import net.multiforge.core.region.AdaptiveRegionTree;
import net.multiforge.core.scheduler.AdaptiveTickExecutor;

import java.nio.file.Path;
import java.util.Arrays;

public final class MultiForgeServerBench {
    private static final int GX = 128, GY = 128, GZ = 128;

    public static void main(String[] args) {
        Path lib = Path.of(args.length > 0 ? args[0] : System.getProperty("multiforge.native.lib", "build/classes/natives/linux-x86_64/libmultiforge_native.so"));
        byte[] resGrid = new byte[GX * GY * GZ];
        byte[] solidGrid = new byte[GX * GY * GZ];
        for (int y = 0; y < 64; y++) {
            for (int z = 0; z < GZ; z++) {
                for (int x = 0; x < GX; x++) {
                    int idx = (y * GZ + z) * GX + x;
                    resGrid[idx] = (y == 0) ? (byte) 255 : (byte) 24; // stone ~6.0
                    solidGrid[idx] = 1;
                }
            }
        }

        // 1. Baseline Java 1-thread (simulating standard Forge tick: 4 active zones, 100k entities + 500 TNTs/tick burst)
        int entityCount = 100_000;
        float[] px = new float[entityCount], py = new float[entityCount], pz = new float[entityCount];
        float[] vx = new float[entityCount], vy = new float[entityCount], vz = new float[entityCount];
        byte[] og = new byte[entityCount];
        for (int i = 0; i < entityCount; i++) {
            px[i] = 32 + (i & 63); py[i] = 70; pz[i] = 32 + ((i >> 6) & 63);
            vx[i] = 0.05f; vy[i] = -0.1f; vz[i] = 0.03f;
        }

        int expCount = 1000;
        float[] ex = new float[expCount], ey = new float[expCount], ez = new float[expCount], er = new float[expCount];
        for (int i = 0; i < expCount; i++) {
            ex[i] = 48 + (i & 31); ey[i] = 65; ez[i] = 48 + ((i >> 5) & 31); er[i] = 4.0f;
        }
        byte[] destroyed = new byte[GX * GY * GZ];

        // Warmup Java baseline
        runJava1TPhysics(solidGrid, px.clone(), py.clone(), pz.clone(), vx.clone(), vy.clone(), vz.clone(), og);
        runJava1TExplosions(resGrid, ex, ey, ez, er, 50, destroyed);

        long t0 = System.nanoTime();
        runJava1TPhysics(solidGrid, px.clone(), py.clone(), pz.clone(), vx.clone(), vy.clone(), vz.clone(), og);
        double javaPhysMs = (System.nanoTime() - t0) / 1_000_000.0;

        Arrays.fill(destroyed, (byte) 0);
        t0 = System.nanoTime();
        int javaHits = runJava1TExplosions(resGrid, ex, ey, ez, er, expCount, destroyed);
        double javaExpMs = (System.nanoTime() - t0) / 1_000_000.0;

        // 2. MultiForge: AdaptiveRegionTree + AdaptiveTickExecutor + PanamaCpuBackend
        MultiForgeConfig cfg = new MultiForgeConfig();
        cfg.computeWorkerThreads = 18; // Physical cores for compute
        cfg.memoryWorkerThreads = 8;   // Capped for Dual-Channel 1866MHz RAM
        cfg.maxRegions = 18;
        cfg.hysteresisTicks = 3;

        AdaptiveRegionTree tree = new AdaptiveRegionTree(cfg);
        try (AdaptiveTickExecutor exec = new AdaptiveTickExecutor(cfg, tree);
             PanamaCpuBackend panama = new PanamaCpuBackend(lib)) {

            // Warmup Panama
            panama.stepEntityPhysicsSoA(solidGrid, GX, GY, GZ, px.clone(), py.clone(), pz.clone(), vx.clone(), vy.clone(), vz.clone(), og, entityCount, cfg.memoryWorkerThreads);
            Arrays.fill(destroyed, (byte) 0);
            panama.raymarchExplosions(resGrid, GX, GY, GZ, ex, ey, ez, er, 50, destroyed, cfg.computeWorkerThreads);

            t0 = System.nanoTime();
            panama.stepEntityPhysicsSoA(solidGrid, GX, GY, GZ, px, py, pz, vx, vy, vz, og, entityCount, cfg.memoryWorkerThreads);
            double mfPhysMs = (System.nanoTime() - t0) / 1_000_000.0;

            Arrays.fill(destroyed, (byte) 0);
            t0 = System.nanoTime();
            int mfHits = panama.raymarchExplosions(resGrid, GX, GY, GZ, ex, ey, ez, er, expCount, destroyed, cfg.computeWorkerThreads);
            double mfExpMs = (System.nanoTime() - t0) / 1_000_000.0;

            // Test 4 active regions ticking in parallel + dynamic split 4 -> 5
            long r0 = System.nanoTime();
            for (int tick = 0; tick < 10; tick++) {
                final int t = tick;
                exec.tickAllRegions(region -> {
                    // Simulate 25k entities per quadrant in parallel
                    panama.stepEntityPhysicsSoA(solidGrid, GX, GY, GZ, px, py, pz, vx, vy, vz, og, 25_000, 4);
                    if (region.id == 1 && t < 4) {
                        // Simulate hot quadrant (>32ms) to trigger dynamic split 4 -> 5
                        try { Thread.sleep(35); } catch (InterruptedException ignored) {}
                    }
                }, region -> 64);
                tree.rebalanceAuto();
            }
            double avgRegionLoopMs = ((System.nanoTime() - r0) / 1_000_000.0) / 10.0;

            System.out.printf("Java 1T Physics (100k entities): %.2f ms%n", javaPhysMs);
            System.out.printf("MultiForge Panama Physics (100k, %dT): %.2f ms (Speedup: %.2fx)%n",
                    cfg.memoryWorkerThreads, mfPhysMs, javaPhysMs / mfPhysMs);
            System.out.printf("Java 1T Explosions (%d TNTs): %.2f ms (hits=%d)%n", expCount, javaExpMs, javaHits);
            System.out.printf("MultiForge Panama Explosions (%d TNTs, %dT): %.2f ms (hits=%d, Speedup: %.2fx)%n",
                    expCount, cfg.computeWorkerThreads, mfExpMs, mfHits, javaExpMs / mfExpMs);
            System.out.printf("Region topology after hot quadrant: %d regions -> %s%n",
                    tree.getRegions().size(), tree.getRegions());
            System.out.printf("Avg 10-tick region loop (with 35ms simulated hot zone): %.2f ms%n", avgRegionLoopMs);
        }
    }

    private static void runJava1TPhysics(byte[] grid, float[] px, float[] py, float[] pz,
                                         float[] vx, float[] vy, float[] vz, byte[] og) {
        int strideZ = GX, strideY = GX * GZ;
        for (int i = 0; i < px.length; i++) {
            float x = px[i], y = py[i], z = pz[i];
            float dx = vx[i], dy = vy[i] - 0.04f, dz = vz[i];
            float nx = x + dx, ny = y + dy, nz = z + dz;
            int ix = (int) Math.floor(nx), iy = (int) Math.floor(ny), iz = (int) Math.floor(nz);
            byte g = 0;
            if (ix >= 0 && ix < GX && iy >= 0 && iy < GY && iz >= 0 && iz < GZ) {
                if (grid[iy * strideY + iz * strideZ + ix] != 0) {
                    if (dy < 0) g = 1;
                    dy = 0; ny = y;
                }
            }
            px[i] = nx; py[i] = ny; pz[i] = nz;
            vx[i] = dx * 0.98f; vy[i] = dy * 0.98f; vz[i] = dz * 0.98f;
            og[i] = g;
        }
    }

    private static int runJava1TExplosions(byte[] resGrid, float[] ex, float[] ey, float[] ez, float[] er,
                                           int count, byte[] outDestroyed) {
        float[] dirs = new float[1352 * 3];
        int idx = 0;
        for (int i = 0; i < 16; i++) for (int j = 0; j < 16; j++) for (int k = 0; k < 16; k++) {
            if (i == 0 || i == 15 || j == 0 || j == 15 || k == 0 || k == 15) {
                double d0 = i / 15.0 * 2.0 - 1.0, d1 = j / 15.0 * 2.0 - 1.0, d2 = k / 15.0 * 2.0 - 1.0;
                double inv = 1.0 / Math.sqrt(d0 * d0 + d1 * d1 + d2 * d2);
                dirs[idx * 3] = (float) (d0 * inv * 0.3);
                dirs[idx * 3 + 1] = (float) (d1 * inv * 0.3);
                dirs[idx * 3 + 2] = (float) (d2 * inv * 0.3);
                idx++;
            }
        }
        int strideZ = GX, strideY = GX * GZ, destroyed = 0;
        for (int e = 0; e < count; e++) {
            float ox = ex[e], oy = ey[e], oz = ez[e], base = er[e];
            for (int r = 0; r < 1352; r++) {
                float dx = dirs[r * 3], dy = dirs[r * 3 + 1], dz = dirs[r * 3 + 2];
                float power = base * (0.7f + ((r * 2654435761L) & 1023L) * (0.6f / 1023.0f));
                float x = ox, y = oy, z = oz;
                while (power > 0.0f) {
                    int ix = (int) Math.floor(x), iy = (int) Math.floor(y), iz = (int) Math.floor(z);
                    if (ix >= 0 && ix < GX && iy >= 0 && iy < GY && iz >= 0 && iz < GZ) {
                        int gidx = iy * strideY + iz * strideZ + ix;
                        int res = resGrid[gidx] & 0xFF;
                        if (res != 0) {
                            if (res == 255) break;
                            power -= (res * 0.25f + 0.3f) * 0.3f;
                            if (power > 0.0f && outDestroyed[gidx] == 0) {
                                outDestroyed[gidx] = 1;
                                destroyed++;
                            }
                        }
                    }
                    power -= 0.225f;
                    x += dx; y += dy; z += dz;
                }
            }
        }
        return destroyed;
    }
}
