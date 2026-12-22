#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <math.h>
#include <omp.h>

static double now_ms(void) {
    return omp_get_wtime() * 1000.0;
}

// 1. TNT Raymarching 1:1 (1352 rays per TNT on 128x128x128 voxel grid)
static double bench_raymarch(int count, const uint8_t *grid, int threads) {
    const int rays_per_tnt = 1352;
    const float step_len = 0.3f;
    const int max_steps = 25;
    uint64_t total_hits = 0;

    omp_set_num_threads(threads);
    double t0 = now_ms();

    #pragma omp parallel for reduction(+:total_hits) schedule(static)
    for (int t = 0; t < count; t++) {
        float ox = 64.0f + (t & 15) - 8.0f;
        float oy = 64.0f;
        float oz = 64.0f + ((t >> 4) & 15) - 8.0f;
        uint64_t local_hits = 0;

        for (int r = 0; r < rays_per_tnt; r++) {
            // Deterministic direction across 6 faces (16x16 grid approx)
            float dx = ((r % 16) / 7.5f - 1.0f);
            float dy = (((r / 16) % 16) / 7.5f - 1.0f);
            float dz = (((r / 256) % 6) / 2.5f - 1.0f);
            float inv_len = 1.0f / sqrtf(dx * dx + dy * dy + dz * dz + 1e-6f);
            dx *= inv_len * step_len;
            dy *= inv_len * step_len;
            dz *= inv_len * step_len;

            float power = 4.0f * (0.7f + (r & 7) * 0.075f);
            float x = ox, y = oy, z = oz;

            for (int s = 0; s < max_steps && power > 0.0f; s++) {
                int ix = (int)x, iy = (int)y, iz = (int)z;
                if ((unsigned)ix < 128 && (unsigned)iy < 128 && (unsigned)iz < 128) {
                    uint8_t blk = grid[(iy << 14) | (iz << 7) | ix];
                    if (blk != 0) {
                        power -= (blk == 2 ? 100.0f : 1.5f);
                        if (power > 0.0f) local_hits++;
                    }
                }
                power -= 0.225f;
                x += dx; y += dy; z += dz;
            }
        }
        total_hits += local_hits;
    }

    double dt = now_ms() - t0;
    if (total_hits == 0xdeadbeefULL) printf("!");
    return dt;
}

// 2. Entity Physics (100k entities, gravity + drag + voxel collision)
static double bench_physics(int count, const uint8_t *grid, int threads) {
    float *px = (float*)malloc(count * sizeof(float));
    float *py = (float*)malloc(count * sizeof(float));
    float *pz = (float*)malloc(count * sizeof(float));
    float *vx = (float*)malloc(count * sizeof(float));
    float *vy = (float*)malloc(count * sizeof(float));
    float *vz = (float*)malloc(count * sizeof(float));

    for (int i = 0; i < count; i++) {
        px[i] = 64.0f + (i & 31);
        py[i] = 70.0f;
        pz[i] = 64.0f + ((i >> 5) & 31);
        vx[i] = 0.1f; vy[i] = -0.2f; vz[i] = 0.05f;
    }

    omp_set_num_threads(threads);
    double t0 = now_ms();

    for (int step = 0; step < 50; step++) {
        #pragma omp parallel for schedule(static)
        for (int i = 0; i < count; i++) {
            float x = px[i], y = py[i], z = pz[i];
            float dx = vx[i], dy = vy[i] - 0.04f, dz = vz[i];

            float nx = x + dx, ny = y + dy, nz = z + dz;
            int ix = (int)nx, iy = (int)ny, iz = (int)nz;
            if ((unsigned)ix < 128 && (unsigned)iy < 128 && (unsigned)iz < 128) {
                if (grid[(iy << 14) | (iz << 7) | ix] != 0) {
                    dy = 0.0f;
                    ny = y;
                }
            }
            px[i] = nx; py[i] = ny; pz[i] = nz;
            vx[i] = dx * 0.98f; vy[i] = dy * 0.98f; vz[i] = dz * 0.98f;
        }
    }

    double dt = (now_ms() - t0) / 50.0;
    volatile float sink = px[0] + py[count - 1];
    (void)sink;
    free(px); free(py); free(pz); free(vx); free(vy); free(vz);
    return dt;
}

// 3. Terrain Gen + Bitpacking (1024 chunks = 16384 sections * 4096 blocks)
static double bench_terrain(int chunks, int threads) {
    int sections = chunks * 16;
    uint64_t *out = (uint64_t*)calloc((size_t)sections * 256, sizeof(uint64_t));

    omp_set_num_threads(threads);
    double t0 = now_ms();

    #pragma omp parallel for schedule(static)
    for (int s = 0; s < sections; s++) {
        uint64_t *sec = out + (size_t)s * 256;
        int cy = s & 15;
        for (int i = 0; i < 4096; i++) {
            int y = (i >> 8) + cy * 16;
            int x = i & 15;
            int z = (i >> 4) & 15;
            // Simple procedural height
            float h = 64.0f + 12.0f * sinf((x + s) * 0.07f) * cosf((z + s) * 0.07f);
            uint64_t block = (y < (int)h) ? 1ULL : 0ULL;
            int bitIndex = i * 4;
            sec[bitIndex >> 6] |= (block << (bitIndex & 63));
        }
    }

    double dt = now_ms() - t0;
    volatile uint64_t sink = out[0];
    (void)sink;
    free(out);
    return dt;
}

int main(void) {
    uint8_t *grid = (uint8_t*)calloc(128 * 128 * 128, 1);
    for (int y = 0; y < 64; y++)
        for (int z = 0; z < 128; z++)
            for (int x = 0; x < 128; x++)
                grid[(y << 14) | (z << 7) | x] = (y == 0) ? 2 : 1;

    int max_t = omp_get_max_threads();
    printf("Max OpenMP threads: %d\n", max_t);

    // Warmup
    bench_raymarch(200, grid, max_t);
    bench_physics(10000, grid, max_t);
    bench_terrain(64, max_t);

    double r1 = bench_raymarch(10000, grid, 1);
    double rm = bench_raymarch(10000, grid, max_t);
    printf("Raymarch 10k TNT (13.52M rays): 1T = %.2f ms | %dT = %.2f ms | Speedup = %.2fx\n", r1, max_t, rm, r1 / rm);

    double p1 = bench_physics(100000, grid, 1);
    double pm = bench_physics(100000, grid, max_t);
    printf("Physics 100k entities:          1T = %.2f ms | %dT = %.2f ms | Speedup = %.2fx\n", p1, max_t, pm, p1 / pm);

    double t1 = bench_terrain(1024, 1);
    double tm = bench_terrain(1024, max_t);
    printf("Terrain 1024 chunks:            1T = %.2f ms | %dT = %.2f ms | Speedup = %.2fx\n", t1, max_t, tm, t1 / tm);

    free(grid);
    return 0;
}
