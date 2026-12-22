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
    private final MethodHandle physicsHandle;
    private final MethodHandle distSqHandle;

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

        MemorySegment physicsAddr = lookup.find("mf_step_entity_physics_soa")
            .orElseThrow(() -> new IllegalStateException("Missing symbol mf_step_entity_physics_soa"));
        this.physicsHandle = linker.downcallHandle(
            physicsAddr,
            FunctionDescriptor.ofVoid(
                ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT
            )
        );

        MemorySegment distSqAddr = lookup.find("mf_batch_distance_sq")
            .orElseThrow(() -> new IllegalStateException("Missing symbol mf_batch_distance_sq"));
        this.distSqHandle = linker.downcallHandle(
            distSqAddr,
            FunctionDescriptor.ofVoid(
                ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_FLOAT,
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT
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
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment gridSeg = callArena.allocateArray(ValueLayout.JAVA_BYTE, solidGrid.length);
            gridSeg.copyFrom(MemorySegment.ofArray(solidGrid));

            MemorySegment pxSeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, count);
            MemorySegment pySeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, count);
            MemorySegment pzSeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, count);
            MemorySegment vxSeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, count);
            MemorySegment vySeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, count);
            MemorySegment vzSeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, count);
            MemorySegment ogSeg = callArena.allocateArray(ValueLayout.JAVA_BYTE, count);

            MemorySegment.copy(posX, 0, pxSeg, ValueLayout.JAVA_FLOAT, 0L, count);
            MemorySegment.copy(posY, 0, pySeg, ValueLayout.JAVA_FLOAT, 0L, count);
            MemorySegment.copy(posZ, 0, pzSeg, ValueLayout.JAVA_FLOAT, 0L, count);
            MemorySegment.copy(velX, 0, vxSeg, ValueLayout.JAVA_FLOAT, 0L, count);
            MemorySegment.copy(velY, 0, vySeg, ValueLayout.JAVA_FLOAT, 0L, count);
            MemorySegment.copy(velZ, 0, vzSeg, ValueLayout.JAVA_FLOAT, 0L, count);

            this.physicsHandle.invokeExact(
                gridSeg, gridX, gridY, gridZ, pxSeg, pySeg, pzSeg, vxSeg, vySeg, vzSeg, ogSeg, count, maxThreads
            );

            MemorySegment.copy(pxSeg, ValueLayout.JAVA_FLOAT, 0L, posX, 0, count);
            MemorySegment.copy(pySeg, ValueLayout.JAVA_FLOAT, 0L, posY, 0, count);
            MemorySegment.copy(pzSeg, ValueLayout.JAVA_FLOAT, 0L, posZ, 0, count);
            MemorySegment.copy(vxSeg, ValueLayout.JAVA_FLOAT, 0L, velX, 0, count);
            MemorySegment.copy(vySeg, ValueLayout.JAVA_FLOAT, 0L, velY, 0, count);
            MemorySegment.copy(vzSeg, ValueLayout.JAVA_FLOAT, 0L, velZ, 0, count);
            MemorySegment.copy(ogSeg, ValueLayout.JAVA_BYTE, 0L, onGround, 0, count);
        } catch (Throwable t) {
            throw new RuntimeException("Panama stepEntityPhysicsSoA failed", t);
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
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment pxSeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, count);
            MemorySegment pySeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, count);
            MemorySegment pzSeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, count);
            MemorySegment outSeg = callArena.allocateArray(ValueLayout.JAVA_FLOAT, count);

            MemorySegment.copy(px, 0, pxSeg, ValueLayout.JAVA_FLOAT, 0L, count);
            MemorySegment.copy(py, 0, pySeg, ValueLayout.JAVA_FLOAT, 0L, count);
            MemorySegment.copy(pz, 0, pzSeg, ValueLayout.JAVA_FLOAT, 0L, count);

            this.distSqHandle.invokeExact(ox, oy, oz, pxSeg, pySeg, pzSeg, outSeg, count, maxThreads);
            MemorySegment.copy(outSeg, ValueLayout.JAVA_FLOAT, 0L, outDistSq, 0, count);
        } catch (Throwable t) {
            throw new RuntimeException("Panama batchDistanceSq failed", t);
        }
    }

    @Override
    public void close() {
        // Library intentionally remains mapped in Arena.global() for OpenMP thread safety.
    }
}
