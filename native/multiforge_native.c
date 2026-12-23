#include <stdint.h>
#include <stddef.h>
#include <math.h>
#include <omp.h>

/*
 * MultiForge 1.16.5 Native Compute Library (x86_64 AVX2 + OpenMP)
 * Called via Java 21 Panama FFM from net.multiforge.core.compute.PanamaCpuBackend.
 */

int mf_raymarch_explosions(
    const uint8_t* resistanceGrid,
    int gridX,
    int gridY,
    int gridZ,
    const float* expPosX,
    const float* expPosY,
    const float* expPosZ,
    const float* expRadius,
    int expCount,
    uint8_t* outDestroyed,
    int maxThreads
) {
    if (!resistanceGrid || !expPosX || !expPosY || !expPosZ || !expRadius || !outDestroyed) {
        return 0;
    }
    if (gridX <= 0 || gridY <= 0 || gridZ <= 0 || expCount <= 0) {
        return 0;
    }
    int threads = maxThreads > 0 ? maxThreads : 1;
    uint64_t destroyed = 0;

    #pragma omp parallel for num_threads(threads) reduction(+:destroyed) schedule(dynamic, 1)
    for (int e = 0; e < expCount; e++) {
        float ox = expPosX[e];
        float oy = expPosY[e];
        float oz = expPosZ[e];
        float radius = expRadius[e];
        if (radius <= 0.0f) continue;

        uint64_t state = (uint64_t)(e + 1) * 0x9E3779B97F4A7C15ULL ^ 0xBF58476D1CE4E5B9ULL;

        for (int j = 0; j < 16; j++) {
            float dyBase = ((float)j / 15.0f) * 2.0f - 1.0f;
            for (int k = 0; k < 16; k++) {
                float dzBase = ((float)k / 15.0f) * 2.0f - 1.0f;
                for (int l = 0; l < 16; l++) {
                    if (j != 0 && j != 15 && k != 0 && k != 15 && l != 0 && l != 15) {
                        continue;
                    }
                    float dx = ((float)l / 15.0f) * 2.0f - 1.0f;
                    float dy = dyBase;
                    float dz = dzBase;
                    float len = sqrtf(dx * dx + dy * dy + dz * dz);
                    if (len < 1e-6f) continue;
                    float scale = 0.3f / len;
                    dx *= scale;
                    dy *= scale;
                    dz *= scale;

                    /* Deterministic fast xorshift64* matching vanilla [0.7, 1.3) variance */
                    state ^= state >> 12;
                    state ^= state << 25;
                    state ^= state >> 27;
                    float rfrac = (float)((state * 0x2545F4914F6CDD1DULL) >> 40) / 16777216.0f;
                    float f = radius * (0.7f + rfrac * 0.6f);

                    float x = ox;
                    float y = oy;
                    float z = oz;

                    while (f > 0.0f) {
                        int ix = (int)floorf(x);
                        int iy = (int)floorf(y);
                        int iz = (int)floorf(z);
                        if ((unsigned)ix < (unsigned)gridX &&
                            (unsigned)iy < (unsigned)gridY &&
                            (unsigned)iz < (unsigned)gridZ) {
                            size_t idx = ((size_t)iy * (size_t)gridZ + (size_t)iz) * (size_t)gridX + (size_t)ix;
                            uint8_t res = resistanceGrid[idx];
                            if (res != 0) {
                                /* Encoded quantized blast resistance: 255 = unbreakable bedrock/obsidian */
                                float blockRes = (res == 255) ? 1200.0f : ((float)res * 0.25f);
                                f -= (blockRes + 0.3f) * 0.3f;
                                if (f > 0.0f) {
                                    if (__atomic_exchange_n(&outDestroyed[idx], 1, __ATOMIC_RELAXED) == 0) {
                                        destroyed++;
                                    }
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
    return (int)destroyed;
}
