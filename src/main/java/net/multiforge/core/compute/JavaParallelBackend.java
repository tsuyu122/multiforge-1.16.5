package net.multiforge.core.compute;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;

/**
 * Pure-JVM multicore fallback backend compatible with Java 11+.
 */
public final class JavaParallelBackend implements ComputeBackend {

    private final ExecutorService computePool;
    private final String backendName;

    public JavaParallelBackend(ExecutorService computePool) {
        this.computePool = computePool;
        this.backendName = "Java-Parallel-CPU";
    }

    @Override
    public String name() {
        return backendName;
    }

    @Override
    public boolean isGpu() {
        return false;
    }

    @Override
    public int raymarchExplosions(
        byte[] resistanceGrid,
        int gridX,
        int gridY,
        int gridZ,
        float[] expPosX,
        float[] expPosY,
        float[] expPosZ,
        float[] expRadius,
        int expCount,
        byte[] outDestroyed,
        int maxThreads
    ) {
        if (expCount <= 0 || gridX <= 0 || gridY <= 0 || gridZ <= 0) {
            return 0;
        }
        int workers = Math.max(1, Math.min(maxThreads, expCount));
        int alreadyMarked = countMarked(outDestroyed);
        CountDownLatch latch = new CountDownLatch(workers);
        int chunk = (expCount + workers - 1) / workers;

        for (int w = 0; w < workers; w++) {
            final int start = w * chunk;
            final int end = Math.min(expCount, start + chunk);
            Runnable task = () -> {
                try {
                    for (int e = start; e < end; e++) {
                        float ox = expPosX[e];
                        float oy = expPosY[e];
                        float oz = expPosZ[e];
                        float radius = expRadius[e];
                        if (radius <= 0.0f) continue;

                        long state = (long) (e + 1) * 0x9E3779B97F4A7C15L ^ 0xBF58476D1CE4E5B9L;
                        for (int j = 0; j < 16; j++) {
                            float dyBase = ((float) j / 15.0f) * 2.0f - 1.0f;
                            for (int k = 0; k < 16; k++) {
                                float dzBase = ((float) k / 15.0f) * 2.0f - 1.0f;
                                for (int l = 0; l < 16; l++) {
                                    if (j != 0 && j != 15 && k != 0 && k != 15 && l != 0 && l != 15) {
                                        continue;
                                    }
                                    float dx = ((float) l / 15.0f) * 2.0f - 1.0f;
                                    float dy = dyBase;
                                    float dz = dzBase;
                                    float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                                    if (len < 1e-6f) continue;
                                    float scale = 0.3f / len;
                                    dx *= scale;
                                    dy *= scale;
                                    dz *= scale;

                                    state ^= state >>> 12;
                                    state ^= state << 25;
                                    state ^= state >>> 27;
                                    float rfrac = (float) ((state * 0x2545F4914F6CDD1DL) >>> 40) / 16777216.0f;
                                    float f = radius * (0.7f + rfrac * 0.6f);
                                    float x = ox;
                                    float y = oy;
                                    float z = oz;

                                    while (f > 0.0f) {
                                        int ix = (int) Math.floor(x);
                                        int iy = (int) Math.floor(y);
                                        int iz = (int) Math.floor(z);
                                        if (ix >= 0 && ix < gridX && iy >= 0 && iy < gridY && iz >= 0 && iz < gridZ) {
                                            int idx = (iy * gridZ + iz) * gridX + ix;
                                            int res = resistanceGrid[idx] & 0xFF;
                                            if (res != 0) {
                                                float blockRes = (res == 255) ? 1200.0f : (res * 0.25f);
                                                f -= (blockRes + 0.3f) * 0.3f;
                                                if (f > 0.0f) {
                                                    // Idempotent write; blocks are counted after the join.
                                                    outDestroyed[idx] = 1;
                                                }
                                            }
                                        } else {
                                            break;
                                        }
                                        x += dx;
                                        y += dy;
                                        z += dz;
                                        f -= 0.225f;
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    latch.countDown();
                }
            };
            if (computePool != null && workers > 1) {
                computePool.execute(task);
            } else {
                task.run();
            }
        }
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return countMarked(outDestroyed) - alreadyMarked;
    }

    private static int countMarked(byte[] mask) {
        int marked = 0;
        for (byte b : mask) {
            if (b != 0) {
                marked++;
            }
        }
        return marked;
    }

    @Override
    public void stepEntityPhysicsSoA(
        byte[] solidGrid,
        int gridX,
        int gridY,
        int gridZ,
        float[] posX,
        float[] posY,
        float[] posZ,
        float[] velX,
        float[] velY,
        float[] velZ,
        byte[] onGround,
        int count,
        int maxThreads
    ) {
        if (count <= 0) return;
        int workers = (computePool != null && maxThreads > 1 && count >= 128) ? Math.min(maxThreads, count / 64) : 1;
        CountDownLatch latch = new CountDownLatch(workers);
        int chunk = (count + workers - 1) / workers;

        for (int w = 0; w < workers; w++) {
            final int start = w * chunk;
            final int end = Math.min(count, start + chunk);
            Runnable task = () -> {
                try {
                    for (int i = start; i < end; i++) {
                        float vy = velY[i] - 0.04f;
                        float vx = velX[i];
                        float vz = velZ[i];
                        float nx = posX[i] + vx;
                        float ny = posY[i] + vy;
                        float nz = posZ[i] + vz;

                        int ix = (int) Math.floor(nx);
                        int iy = (int) Math.floor(ny);
                        int iz = (int) Math.floor(nz);
                        byte ground = 0;
                        if (ix >= 0 && ix < gridX && iy >= 0 && iy < gridY && iz >= 0 && iz < gridZ) {
                            int idx = (iy * gridZ + iz) * gridX + ix;
                            if (solidGrid[idx] != 0) {
                                ny = posY[i];
                                vy = 0.0f;
                                vx *= 0.7f;
                                vz *= 0.7f;
                                ground = 1;
                            }
                        }
                        posX[i] = nx;
                        posY[i] = ny;
                        posZ[i] = nz;
                        velX[i] = vx * 0.98f;
                        velY[i] = vy * 0.98f;
                        velZ[i] = vz * 0.98f;
                        onGround[i] = ground;
                    }
                } finally {
                    latch.countDown();
                }
            };
            if (computePool != null && workers > 1) {
                computePool.execute(task);
            } else {
                task.run();
            }
        }
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void batchDistanceSq(
        float ox,
        float oy,
        float oz,
        float[] px,
        float[] py,
        float[] pz,
        float[] outDistSq,
        int count,
        int maxThreads
    ) {
        if (count <= 0) return;
        int workers = (computePool != null && maxThreads > 1 && count >= 256) ? Math.min(maxThreads, count / 128) : 1;
        CountDownLatch latch = new CountDownLatch(workers);
        int chunk = (count + workers - 1) / workers;
        for (int w = 0; w < workers; w++) {
            final int start = w * chunk;
            final int end = Math.min(count, start + chunk);
            Runnable task = () -> {
                try {
                    for (int i = start; i < end; i++) {
                        float dx = px[i] - ox;
                        float dy = py[i] - oy;
                        float dz = pz[i] - oz;
                        outDistSq[i] = dx * dx + dy * dy + dz * dz;
                    }
                } finally {
                    latch.countDown();
                }
            };
            if (computePool != null && workers > 1) {
                computePool.execute(task);
            } else {
                task.run();
            }
        }
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
