package net.multiforge.core.compute;

/**
 * Compute backend abstraction for heavy MultiForge batch kernels.
 * Implemented by {@link JavaParallelBackend} (Java 8+) and
 * {@code PanamaCpuBackend} (Java 21+ Multi-Release with AVX2/OpenMP native library).
 */
public interface ComputeBackend extends AutoCloseable {

    String name();

    boolean isGpu();

    int raymarchExplosions(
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
    );

    @Override
    default void close() {
    }
}
