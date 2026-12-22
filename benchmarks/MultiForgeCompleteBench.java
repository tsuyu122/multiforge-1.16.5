package net.multiforge.bench;

import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.lang.management.ManagementFactory;
import com.sun.management.OperatingSystemMXBean;
import java.nio.file.Path;
import java.util.concurrent.locks.LockSupport;

public final class MultiForgeCompleteBench {
    private static final int GX = 64, GY = 64, GZ = 64; // 262,144 voxels
    private static final int EGX = 128, EGY = 128, EGZ = 128;

    public static void main(String[] args) throws Throwable {
        Arena arena = Arena.ofShared();
        Path libPath = Path.of(args.length > 0 ? args[0] : System.getProperty("multiforge.native.lib", "build/classes/natives/linux-x86_64/libmultiforge_native.so"));
        SymbolLookup lookup = SymbolLookup.libraryLookup(libPath, arena);
        Linker linker = Linker.nativeLinker();

        MethodHandle hExp = linker.downcallHandle(lookup.find("mf_raymarch_explosions").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));

        MethodHandle hPhys = linker.downcallHandle(lookup.find("mf_step_entity_physics_soa").orElseThrow(),
                FunctionDescriptor.ofVoid(
                        ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

        MethodHandle hTerr = linker.downcallHandle(lookup.find("mf_generate_and_bitpack_chunks").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG,
                        ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));

        MethodHandle hLight = linker.downcallHandle(lookup.find("mf_propagate_lighting_3d").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

        MethodHandle hFluid = linker.downcallHandle(lookup.find("mf_step_fluids_3d").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

        MethodHandle hRed = linker.downcallHandle(lookup.find("mf_step_redstone").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

        // 1. Physics (100k entities, resident off-heap)
        int entN = 100_000;
        byte[] solidJava = new byte[EGX * EGY * EGZ];
        for (int y = 0; y < 64; y++) for (int z = 0; z < EGZ; z++) for (int x = 0; x < EGX; x++)
            solidJava[(y * EGZ + z) * EGX + x] = 1;
        MemorySegment solidSeg = arena.allocateArray(ValueLayout.JAVA_BYTE, solidJava.length);
        solidSeg.copyFrom(MemorySegment.ofArray(solidJava));

        float[] px = new float[entN], py = new float[entN], pz = new float[entN];
        float[] vx = new float[entN], vy = new float[entN], vz = new float[entN];
        byte[] og = new byte[entN];
        for (int i = 0; i < entN; i++) {
            px[i] = 32 + (i & 63); py[i] = 70; pz[i] = 32 + ((i >> 6) & 63);
            vx[i] = 0.05f; vy[i] = -0.1f; vz[i] = 0.03f;
        }
        MemorySegment pxS = arena.allocateArray(ValueLayout.JAVA_FLOAT, entN); pxS.copyFrom(MemorySegment.ofArray(px));
        MemorySegment pyS = arena.allocateArray(ValueLayout.JAVA_FLOAT, entN); pyS.copyFrom(MemorySegment.ofArray(py));
        MemorySegment pzS = arena.allocateArray(ValueLayout.JAVA_FLOAT, entN); pzS.copyFrom(MemorySegment.ofArray(pz));
        MemorySegment vxS = arena.allocateArray(ValueLayout.JAVA_FLOAT, entN); vxS.copyFrom(MemorySegment.ofArray(vx));
        MemorySegment vyS = arena.allocateArray(ValueLayout.JAVA_FLOAT, entN); vyS.copyFrom(MemorySegment.ofArray(vy));
        MemorySegment vzS = arena.allocateArray(ValueLayout.JAVA_FLOAT, entN); vzS.copyFrom(MemorySegment.ofArray(vz));
        MemorySegment ogS = arena.allocateArray(ValueLayout.JAVA_BYTE, entN);

        // Warmup & measure Physics (10 ticks avg)
        for (int i = 0; i < 5; i++) hPhys.invokeExact(solidSeg, EGX, EGY, EGZ, pxS, pyS, pzS, vxS, vyS, vzS, ogS, entN, 8);
        long t0 = System.nanoTime();
        for (int i = 0; i < 20; i++) hPhys.invokeExact(solidSeg, EGX, EGY, EGZ, pxS, pyS, pzS, vxS, vyS, vzS, ogS, entN, 8);
        double mfPhysMs = (System.nanoTime() - t0) / 20_000_000.0;

        runJava1TPhysics(solidJava, px, py, pz, vx, vy, vz, og);
        t0 = System.nanoTime();
        for (int i = 0; i < 20; i++) runJava1TPhysics(solidJava, px, py, pz, vx, vy, vz, og);
        double jPhysMs = (System.nanoTime() - t0) / 20_000_000.0;

        // 2. Explosions 10,000 TNTs (13.52M rays)
        int expN = 10_000;
        byte[] resJava = new byte[EGX * EGY * EGZ];
        for (int y = 0; y < 64; y++) for (int z = 0; z < EGZ; z++) for (int x = 0; x < EGX; x++)
            resJava[(y * EGZ + z) * EGX + x] = (y == 0) ? (byte) 255 : (byte) 24;
        MemorySegment resSeg = arena.allocateArray(ValueLayout.JAVA_BYTE, resJava.length);
        resSeg.copyFrom(MemorySegment.ofArray(resJava));
        MemorySegment destSeg = arena.allocateArray(ValueLayout.JAVA_BYTE, resJava.length);
        float[] ex = new float[expN], ey = new float[expN], ez = new float[expN], er = new float[expN];
        for (int i = 0; i < expN; i++) {
            ex[i] = 48 + (i & 31); ey[i] = 65; ez[i] = 48 + ((i >> 5) & 31); er[i] = 4.0f;
        }
        MemorySegment exS = arena.allocateArray(ValueLayout.JAVA_FLOAT, expN); exS.copyFrom(MemorySegment.ofArray(ex));
        MemorySegment eyS = arena.allocateArray(ValueLayout.JAVA_FLOAT, expN); eyS.copyFrom(MemorySegment.ofArray(ey));
        MemorySegment ezS = arena.allocateArray(ValueLayout.JAVA_FLOAT, expN); ezS.copyFrom(MemorySegment.ofArray(ez));
        MemorySegment erS = arena.allocateArray(ValueLayout.JAVA_FLOAT, expN); erS.copyFrom(MemorySegment.ofArray(er));

        int mfExpHits = (int) hExp.invokeExact(resSeg, EGX, EGY, EGZ, exS, eyS, ezS, erS, expN, destSeg, 36);
        destSeg.fill((byte) 0);
        t0 = System.nanoTime();
        mfExpHits = (int) hExp.invokeExact(resSeg, EGX, EGY, EGZ, exS, eyS, ezS, erS, expN, destSeg, 36);
        double mfExpMs = (System.nanoTime() - t0) / 1_000_000.0;

        byte[] destJava = new byte[resJava.length];
        t0 = System.nanoTime();
        int jExpHits = runJava1TExplosions(resJava, ex, ey, ez, er, expN, destJava);
        double jExpMs = (System.nanoTime() - t0) / 1_000_000.0;

        // 3. Terrain 1,024 chunks (16,384 sections)
        int chunks = 1024;
        MemorySegment terrSeg = arena.allocateArray(ValueLayout.JAVA_LONG, chunks * 16 * 256);
        long mfTerr = (long) hTerr.invokeExact(chunks, terrSeg, 36);
        t0 = System.nanoTime();
        mfTerr = (long) hTerr.invokeExact(chunks, terrSeg, 36);
        double mfTerrMs = (System.nanoTime() - t0) / 1_000_000.0;

        long[] terrJava = new long[chunks * 16 * 256];
        runJava1TTerrain(64, terrJava);
        t0 = System.nanoTime();
        long jTerr = runJava1TTerrain(chunks, terrJava);
        double jTerrMs = (System.nanoTime() - t0) / 1_000_000.0;

        // 4. Lighting 3D (262,144 voxels, 15 steps)
        int voxN = GX * GY * GZ;
        byte[] opJ = new byte[voxN], laJ = new byte[voxN], lbJ = new byte[voxN];
        laJ[(32 * GZ + 32) * GX + 32] = 15;
        MemorySegment opS = arena.allocateArray(ValueLayout.JAVA_BYTE, voxN); opS.copyFrom(MemorySegment.ofArray(opJ));
        MemorySegment laS = arena.allocateArray(ValueLayout.JAVA_BYTE, voxN); laS.copyFrom(MemorySegment.ofArray(laJ));
        MemorySegment lbS = arena.allocateArray(ValueLayout.JAVA_BYTE, voxN);

        long mfLight = (long) hLight.invokeExact(opS, laS, lbS, GX, GY, GZ, 15, 18);
        laS.copyFrom(MemorySegment.ofArray(laJ)); lbS.fill((byte) 0);
        t0 = System.nanoTime();
        mfLight = (long) hLight.invokeExact(opS, laS, lbS, GX, GY, GZ, 15, 18);
        double mfLightMs = (System.nanoTime() - t0) / 1_000_000.0;

        t0 = System.nanoTime();
        long jLight = runJava1TLighting(opJ, laJ, lbJ, 15);
        double jLightMs = (System.nanoTime() - t0) / 1_000_000.0;

        // 5. Fluids 3D (262,144 cells)
        byte[] flSolJ = new byte[voxN], flInJ = new byte[voxN], flOutJ = new byte[voxN];
        for (int z = 1; z < GZ - 1; z++) for (int x = 1; x < GX - 1; x++) flSolJ[(10 * GZ + z) * GX + x] = 1;
        flInJ[(11 * GZ + 32) * GX + 30] = 8; flInJ[(11 * GZ + 32) * GX + 32] = 8;
        MemorySegment flSolS = arena.allocateArray(ValueLayout.JAVA_BYTE, voxN); flSolS.copyFrom(MemorySegment.ofArray(flSolJ));
        MemorySegment flInS = arena.allocateArray(ValueLayout.JAVA_BYTE, voxN); flInS.copyFrom(MemorySegment.ofArray(flInJ));
        MemorySegment flOutS = arena.allocateArray(ValueLayout.JAVA_BYTE, voxN);

        long mfFluid = (long) hFluid.invokeExact(flSolS, flInS, flOutS, GX, GY, GZ, 12);
        t0 = System.nanoTime();
        mfFluid = (long) hFluid.invokeExact(flSolS, flInS, flOutS, GX, GY, GZ, 12);
        double mfFluidMs = (System.nanoTime() - t0) / 1_000_000.0;

        t0 = System.nanoTime();
        long jFluid = runJava1TFluids(flSolJ, flInJ, flOutJ);
        double jFluidMs = (System.nanoTime() - t0) / 1_000_000.0;

        // 6. Redstone 3D (262,144 cells, 15 steps)
        byte[] wireJ = new byte[voxN], rpaJ = new byte[voxN], rpbJ = new byte[voxN];
        for (int i = 0; i < voxN; i++) wireJ[i] = 1;
        rpaJ[(32 * GZ + 32) * GX + 32] = 15;
        MemorySegment wireS = arena.allocateArray(ValueLayout.JAVA_BYTE, voxN); wireS.copyFrom(MemorySegment.ofArray(wireJ));
        MemorySegment rpaS = arena.allocateArray(ValueLayout.JAVA_BYTE, voxN); rpaS.copyFrom(MemorySegment.ofArray(rpaJ));
        MemorySegment rpbS = arena.allocateArray(ValueLayout.JAVA_BYTE, voxN);

        long mfRed = (long) hRed.invokeExact(wireS, rpaS, rpbS, GX, GY, GZ, 15, 18);
        rpaS.copyFrom(MemorySegment.ofArray(rpaJ)); rpbS.fill((byte) 0);
        t0 = System.nanoTime();
        mfRed = (long) hRed.invokeExact(wireS, rpaS, rpbS, GX, GY, GZ, 15, 18);
        double mfRedMs = (System.nanoTime() - t0) / 1_000_000.0;

        t0 = System.nanoTime();
        long jRed = runJava1TRedstone(wireJ, rpaJ, rpbJ, 15);
        double jRedMs = (System.nanoTime() - t0) / 1_000_000.0;

        // 7. Adaptive 20 TPS Pacing CPU usage test (2 seconds with 20k entities/tick)
        OperatingSystemMXBean osBean = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        osBean.getProcessCpuLoad(); // prime
        long pStart = System.nanoTime();
        for (int tick = 0; tick < 40; tick++) {
            long tickStart = System.nanoTime();
            hPhys.invokeExact(solidSeg, EGX, EGY, EGZ, pxS, pyS, pzS, vxS, vyS, vzS, ogS, 20_000, 4);
            long elapsedNs = System.nanoTime() - tickStart;
            long sleepNs = 50_000_000L - elapsedNs;
            if (sleepNs > 0) LockSupport.parkNanos(sleepNs);
        }
        double cpuLoadPct = osBean.getProcessCpuLoad() * 100.0;
        double totalPacingSec = (System.nanoTime() - pStart) / 1e9;

        System.out.printf("PHYSICS_100K | Java1T=%.3f ms | MultiForge_OffHeap=%.3f ms | Speedup=%.2fx%n", jPhysMs, mfPhysMs, jPhysMs / mfPhysMs);
        System.out.printf("EXPLOSIONS_10K | Java1T=%.2f ms (hits=%d) | MultiForge_36T=%.2f ms (hits=%d) | Speedup=%.2fx%n", jExpMs, jExpHits, mfExpMs, mfExpHits, jExpMs / mfExpMs);
        System.out.printf("TERRAIN_1024 | Java1T=%.2f ms (solids=%d) | MultiForge_36T=%.2f ms (solids=%d) | Speedup=%.2fx%n", jTerrMs, jTerr, mfTerrMs, mfTerr, jTerrMs / mfTerrMs);
        System.out.printf("LIGHTING_262K | Java1T=%.2f ms (sum=%d) | MultiForge_18T=%.2f ms (sum=%d) | Speedup=%.2fx%n", jLightMs, jLight, mfLightMs, mfLight, jLightMs / mfLightMs);
        System.out.printf("FLUIDS_262K | Java1T=%.2f ms (act=%d) | MultiForge_12T=%.2f ms (act=%d) | Speedup=%.2fx%n", jFluidMs, jFluid, mfFluidMs, mfFluid, jFluidMs / mfFluidMs);
        System.out.printf("REDSTONE_262K | Java1T=%.2f ms (sum=%d) | MultiForge_18T=%.2f ms (sum=%d) | Speedup=%.2fx%n", jRedMs, jRed, mfRedMs, mfRed, jRedMs / mfRedMs);
        System.out.printf("PACING_20TPS | 40 ticks in %.2fs | Process CPU Load=%.2f%%%n", totalPacingSec, cpuLoadPct);

        arena.close();
    }

    private static void runJava1TPhysics(byte[] grid, float[] px, float[] py, float[] pz,
                                         float[] vx, float[] vy, float[] vz, byte[] og) {
        int strideZ = EGX, strideY = EGX * EGZ;
        for (int i = 0; i < px.length; i++) {
            float x = px[i], y = py[i], z = pz[i];
            float dx = vx[i], dy = vy[i] - 0.04f, dz = vz[i];
            float nx = x + dx, ny = y + dy, nz = z + dz;
            int ix = (int) Math.floor(nx), iy = (int) Math.floor(ny), iz = (int) Math.floor(nz);
            byte g = 0;
            if (ix >= 0 && ix < EGX && iy >= 0 && iy < EGY && iz >= 0 && iz < EGZ) {
                if (grid[iy * strideY + iz * strideZ + ix] != 0) { if (dy < 0) g = 1; dy = 0; ny = y; }
            }
            px[i] = nx; py[i] = ny; pz[i] = nz;
            vx[i] = dx * 0.98f; vy[i] = dy * 0.98f; vz[i] = dz * 0.98f; og[i] = g;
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
        int strideZ = EGX, strideY = EGX * EGZ, destroyed = 0;
        for (int e = 0; e < count; e++) {
            float ox = ex[e], oy = ey[e], oz = ez[e], base = er[e];
            for (int r = 0; r < 1352; r++) {
                float dx = dirs[r * 3], dy = dirs[r * 3 + 1], dz = dirs[r * 3 + 2];
                float power = base * (0.7f + ((r * 2654435761L) & 1023L) * (0.6f / 1023.0f));
                float x = ox, y = oy, z = oz;
                while (power > 0.0f) {
                    int ix = (int) Math.floor(x), iy = (int) Math.floor(y), iz = (int) Math.floor(z);
                    if (ix >= 0 && ix < EGX && iy >= 0 && iy < EGY && iz >= 0 && iz < EGZ) {
                        int gidx = iy * strideY + iz * strideZ + ix;
                        int res = resGrid[gidx] & 0xFF;
                        if (res != 0) {
                            if (res == 255) break;
                            power -= (res * 0.25f + 0.3f) * 0.3f;
                            if (power > 0.0f && outDestroyed[gidx] == 0) { outDestroyed[gidx] = 1; destroyed++; }
                        }
                    }
                    power -= 0.225f; x += dx; y += dy; z += dz;
                }
            }
        }
        return destroyed;
    }

    private static long runJava1TTerrain(int chunks, long[] outLongs) {
        int sections = chunks * 16;
        long solid = 0;
        for (int s = 0; s < sections; s++) {
            int base = s * 256;
            java.util.Arrays.fill(outLongs, base, base + 256, 0L);
            int cy = s & 15, cidx = s >> 4, cx = cidx & 31, cz = cidx >> 5;
            for (int i = 0; i < 4096; i++) {
                int ly = i >> 8, lz = (i >> 4) & 15, lx = i & 15;
                int wx = (cx << 4) + lx, wy = (cy << 4) + ly, wz = (cz << 4) + lz;
                float h = 64.0f + 14.0f * (float) Math.sin(wx * 0.031f) * (float) Math.cos(wz * 0.031f)
                                + 5.0f * (float) Math.sin((wx + wz) * 0.09f);
                long blk = (wy < (int) h) ? ((wy == 0) ? 2L : 1L) : 0L;
                if (blk != 0) solid++;
                int bitIdx = i * 4;
                outLongs[base + (bitIdx >> 6)] |= (blk << (bitIdx & 63));
            }
        }
        return solid;
    }

    private static long runJava1TLighting(byte[] opacity, byte[] la, byte[] lb, int steps) {
        int sy = GX * GZ;
        for (int step = 0; step < steps; step++) {
            byte[] src = ((step & 1) != 0) ? lb : la;
            byte[] dst = ((step & 1) != 0) ? la : lb;
            for (int y = 1; y < GY - 1; y++) for (int z = 1; z < GZ - 1; z++) {
                int row = y * sy + z * GX;
                for (int x = 1; x < GX - 1; x++) {
                    int idx = row + x;
                    int op = opacity[idx] & 0xFF;
                    if (op >= 15) { dst[idx] = 0; continue; }
                    int m = src[idx] & 0xFF;
                    int mx = Math.max(Math.max(src[idx - 1] & 0xFF, src[idx + 1] & 0xFF),
                             Math.max(Math.max(src[idx - GX] & 0xFF, src[idx + GX] & 0xFF),
                                      Math.max(src[idx - sy] & 0xFF, src[idx + sy] & 0xFF)));
                    int att = op + 1;
                    int prop = (mx > att) ? (mx - att) : 0;
                    dst[idx] = (byte) Math.max(prop, m);
                }
            }
        }
        byte[] fin = ((steps & 1) != 0) ? lb : la;
        long sum = 0;
        for (byte b : fin) sum += (b & 0xFF);
        return sum;
    }

    private static long runJava1TFluids(byte[] solid, byte[] fin, byte[] fout) {
        int sy = GX * GZ;
        long active = 0;
        for (int y = 1; y < GY - 1; y++) for (int z = 1; z < GZ - 1; z++) {
            int row = y * sy + z * GX;
            for (int x = 1; x < GX - 1; x++) {
                int idx = row + x;
                if (solid[idx] != 0) { fout[idx] = 0; continue; }
                int cur = fin[idx] & 0xFF, above = fin[idx + sy] & 0xFF;
                if (cur == 8 || above > 0) { fout[idx] = 8; active++; continue; }
                int adj = (fin[idx - 1] == 8 ? 1 : 0) + (fin[idx + 1] == 8 ? 1 : 0)
                        + (fin[idx - GX] == 8 ? 1 : 0) + (fin[idx + GX] == 8 ? 1 : 0);
                if (adj >= 2 && solid[idx - sy] != 0) { fout[idx] = 8; active++; continue; }
                int mx = Math.max(Math.max(fin[idx - 1] & 0xFF, fin[idx + 1] & 0xFF),
                                  Math.max(fin[idx - GX] & 0xFF, fin[idx + GX] & 0xFF));
                int res = Math.max(mx > 1 ? mx - 1 : 0, cur);
                fout[idx] = (byte) res;
                if (res > 0) active++;
            }
        }
        return active;
    }

    private static long runJava1TRedstone(byte[] wire, byte[] pa, byte[] pb, int steps) {
        int sy = GX * GZ;
        for (int step = 0; step < steps; step++) {
            byte[] src = ((step & 1) != 0) ? pb : pa;
            byte[] dst = ((step & 1) != 0) ? pa : pb;
            for (int y = 1; y < GY - 1; y++) for (int z = 1; z < GZ - 1; z++) {
                int row = y * sy + z * GX;
                for (int x = 1; x < GX - 1; x++) {
                    int idx = row + x;
                    if (wire[idx] == 0) { dst[idx] = 0; continue; }
                    int m = src[idx] & 0xFF;
                    int mx = Math.max(Math.max(src[idx - 1] & 0xFF, src[idx + 1] & 0xFF),
                                      Math.max(src[idx - GX] & 0xFF, src[idx + GX] & 0xFF));
                    dst[idx] = (byte) Math.max(mx > 1 ? mx - 1 : 0, m);
                }
            }
        }
        byte[] fin = ((steps & 1) != 0) ? pb : pa;
        long sum = 0;
        for (byte b : fin) sum += (b & 0xFF);
        return sum;
    }
}
