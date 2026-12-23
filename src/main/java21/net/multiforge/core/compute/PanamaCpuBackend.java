package net.multiforge.core.compute;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

/**
 * Java 21+ Panama FFM AVX2/OpenMP backend backed by {@code libmultiforge_native.so}.
 * Packaged under {@code META-INF/versions/21/} in the Multi-Release JAR.
 */
public final class PanamaCpuBackend implements ComputeBackend {

    private final MethodHandle raymarchHandle;

    public PanamaCpuBackend(Path libraryPath) {
        // Keep the OpenMP-backed DSO mapped for the JVM lifetime (Arena.global) so libgomp worker threads never hit unmapped code on shutdown.
        SymbolLookup lookup = SymbolLookup.libraryLookup(libraryPath, Arena.global());
        Linker linker = Linker.nativeLinker();

        MemorySegment raymarchAddr = lookup.find("mf_raymarch_explosions")
            .orElseThrow(() -> new IllegalStateException("Missing symbol mf_raymarch_explosions"));
        this.raymarchHandle = linker.downcallHandle(
            raymarchAddr,
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT
            )
        );
    }

    @Override
    public String name() {
        return "Panama-CPU-AVX2";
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
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment resSeg = callArena.allocateArray(ValueLayout.JAVA_BYTE, resistanceGrid.length);
            resSeg.copyFrom(MemorySegment.ofArray(resistanceGrid));

            MemorySegment xSeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, expCount);
            MemorySegment ySeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, expCount);
            MemorySegment zSeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, expCount);
            MemorySegment rSeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, expCount);

            MemorySegment.copy(expPosX, 0, xSeg, ValueLayout.JAVA_FLOAT, 0L, expCount);
            MemorySegment.copy(expPosY, 0, ySeg, ValueLayout.JAVA_FLOAT, 0L, expCount);
            MemorySegment.copy(expPosZ, 0, zSeg, ValueLayout.JAVA_FLOAT, 0L, expCount);
            MemorySegment.copy(expRadius, 0, rSeg, ValueLayout.JAVA_FLOAT, 0L, expCount);

            MemorySegment outSeg = callArena.allocateArray(ValueLayout.JAVA_BYTE, outDestroyed.length);
            int destroyed = (int) this.raymarchHandle.invokeExact(
                resSeg, gridX, gridY, gridZ, xSeg, ySeg, zSeg, rSeg, expCount, outSeg, maxThreads
            );
            MemorySegment.ofArray(outDestroyed).copyFrom(outSeg);
            return destroyed;
        } catch (Throwable t) {
            throw new RuntimeException("Panama raymarchExplosions failed", t);
        }
    }

    @Override
    public void close() {
        // Library intentionally remains mapped in Arena.global() for OpenMP thread safety.
    }
}
