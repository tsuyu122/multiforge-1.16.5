package net.multiforge.core.metrics;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lock-free / low-overhead server tick and worker telemetry.
 */
public final class TickMetrics {

    private static final int WINDOW_SIZE = 1200; // 60s at 20 TPS

    private final double[] tickSamplesMs = new double[WINDOW_SIZE];
    private int cursor = 0;
    private int filled = 0;

    private final AtomicLong totalTicks = new AtomicLong(0L);
    private final AtomicLong parallelEntityTicks = new AtomicLong(0L);
    private final AtomicLong sequentialEntityTicks = new AtomicLong(0L);
    private final AtomicLong parallelExplosions = new AtomicLong(0L);
    private final AtomicLong parallelExposures = new AtomicLong(0L);
    private final AtomicLong chunkFastPathHits = new AtomicLong(0L);
    private final AtomicLong workerErrors = new AtomicLong(0L);
    private final AtomicLong timeoutTrips = new AtomicLong(0L);
    private final AtomicLong explosionNanos = new AtomicLong(0L);
    private final AtomicLong timedExplosions = new AtomicLong(0L);

    public synchronized void recordTickMs(double ms) {
        tickSamplesMs[cursor] = ms;
        cursor = (cursor + 1) % WINDOW_SIZE;
        if (filled < WINDOW_SIZE) {
            filled++;
        }
        totalTicks.incrementAndGet();
    }

    /** Clears counters and the tick window, e.g. before an A/B comparison. */
    public synchronized void reset() {
        cursor = 0;
        filled = 0;
        for (AtomicLong counter : new AtomicLong[] {
            totalTicks, parallelEntityTicks, sequentialEntityTicks, parallelExplosions,
            parallelExposures, chunkFastPathHits, workerErrors, timeoutTrips,
            explosionNanos, timedExplosions
        }) {
            counter.set(0L);
        }
    }

    public synchronized Snapshot snapshot() {
        if (filled == 0) {
            return new Snapshot(0.0, 0.0, 0.0, 0.0, 0.0, 20.0, 0L);
        }
        double[] copy = new double[filled];
        double sum60 = 0.0;
        double sum5 = 0.0;
        double sum1 = 0.0;
        int n5 = Math.min(100, filled);
        int n1 = Math.min(20, filled);

        for (int i = 0; i < filled; i++) {
            int idx = (cursor - 1 - i + WINDOW_SIZE) % WINDOW_SIZE;
            double v = tickSamplesMs[idx];
            copy[i] = v;
            sum60 += v;
            if (i < n5) sum5 += v;
            if (i < n1) sum1 += v;
        }
        Arrays.sort(copy);
        double avg1 = sum1 / n1;
        double avg5 = sum5 / n5;
        double avg60 = sum60 / filled;
        double p95 = copy[Math.min(filled - 1, (int) Math.floor(filled * 0.95))];
        double p99 = copy[Math.min(filled - 1, (int) Math.floor(filled * 0.99))];
        double tps = avg5 <= 50.0 ? 20.0 : Math.min(20.0, 1000.0 / avg5);
        return new Snapshot(avg1, avg5, avg60, p95, p99, tps, totalTicks.get());
    }

    public void addParallelEntityTicks(long n) { parallelEntityTicks.addAndGet(n); }
    public void addSequentialEntityTicks(long n) { sequentialEntityTicks.addAndGet(n); }
    public void incParallelExplosions() { parallelExplosions.incrementAndGet(); }
    public void incParallelExposures() { parallelExposures.incrementAndGet(); }
    public void incChunkFastPathHits() { chunkFastPathHits.incrementAndGet(); }
    public void incWorkerErrors() { workerErrors.incrementAndGet(); }
    public void incTimeoutTrips() { timeoutTrips.incrementAndGet(); }

    public void addExplosionNanos(long nanos) {
        explosionNanos.addAndGet(nanos);
        timedExplosions.incrementAndGet();
    }

    /** Mean time the server thread spent collecting the blocks of one parallel explosion. */
    public double averageExplosionMs() {
        long n = timedExplosions.get();
        return n == 0L ? 0.0 : explosionNanos.get() / 1_000_000.0 / n;
    }

    public long getParallelEntityTicks() { return parallelEntityTicks.get(); }
    public long getSequentialEntityTicks() { return sequentialEntityTicks.get(); }
    public long getParallelExplosions() { return parallelExplosions.get(); }
    public long getParallelExposures() { return parallelExposures.get(); }
    public long getChunkFastPathHits() { return chunkFastPathHits.get(); }
    public long getWorkerErrors() { return workerErrors.get(); }
    public long getTimeoutTrips() { return timeoutTrips.get(); }

    /** Percentage of entity ticks that ran on workers, 0 when nothing has ticked. */
    public double parallelEntityShare() {
        long parallel = parallelEntityTicks.get();
        long total = parallel + sequentialEntityTicks.get();
        return total == 0L ? 0.0 : 100.0 * parallel / total;
    }

    public static final class Snapshot {
        public final double avg1sMs;
        public final double avg5sMs;
        public final double avg60sMs;
        public final double p95Ms;
        public final double p99Ms;
        public final double tps;
        public final long totalTicks;

        Snapshot(double avg1sMs, double avg5sMs, double avg60sMs, double p95Ms, double p99Ms, double tps, long totalTicks) {
            this.avg1sMs = avg1sMs;
            this.avg5sMs = avg5sMs;
            this.avg60sMs = avg60sMs;
            this.p95Ms = p95Ms;
            this.p99Ms = p99Ms;
            this.tps = tps;
            this.totalTicks = totalTicks;
        }
    }
}
