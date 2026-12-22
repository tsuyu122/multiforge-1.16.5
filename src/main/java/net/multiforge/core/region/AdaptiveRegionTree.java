package net.multiforge.core.region;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.multiforge.core.MultiForgeConfig;

/**
 * Adaptive spatial quadtree/BSP partitioning loaded chunks into load-balanced regions.
 */
public final class AdaptiveRegionTree {

    private static final int WORLD_CHUNK_LIMIT = 1875000;

    private final MultiForgeConfig config;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Node root;
    private volatile List<Region> cachedLeaves = Collections.emptyList();
    /** Live leaf count; cachedLeaves lags behind while a rebalance pass is running. */
    private int leafCount = 4;

    public AdaptiveRegionTree(MultiForgeConfig config) {
        this.config = config;
        Region qSW = new Region(nextId.getAndIncrement(), -WORLD_CHUNK_LIMIT, -1, -WORLD_CHUNK_LIMIT, -1);
        Region qNW = new Region(nextId.getAndIncrement(), -WORLD_CHUNK_LIMIT, -1, 0, WORLD_CHUNK_LIMIT);
        Region qSE = new Region(nextId.getAndIncrement(), 0, WORLD_CHUNK_LIMIT, -WORLD_CHUNK_LIMIT, -1);
        Region qNE = new Region(nextId.getAndIncrement(), 0, WORLD_CHUNK_LIMIT, 0, WORLD_CHUNK_LIMIT);
        Node west = new Node(false, -1, new Node(qSW), new Node(qNW));
        Node east = new Node(false, -1, new Node(qSE), new Node(qNE));
        this.root = new Node(true, -1, west, east);
        refreshLeaves();
    }

    public List<Region> getRegions() {
        return this.cachedLeaves;
    }

    public Region findRegion(int cx, int cz) {
        Node cur = this.root;
        while (!cur.isLeaf()) {
            int coord = cur.splitX ? cx : cz;
            cur = coord <= cur.splitCoord ? cur.left : cur.right;
        }
        return cur.leaf;
    }

    public synchronized boolean rebalance(int activeRegionPivotCx, int activeRegionPivotCz, int targetRegionId) {
        boolean changed = evaluateNode(this.root, activeRegionPivotCx, activeRegionPivotCz, targetRegionId);
        if (changed) {
            refreshLeaves();
        }
        return changed;
    }

    public synchronized boolean rebalanceAuto() {
        boolean changed = evaluateAuto(this.root);
        if (changed) {
            refreshLeaves();
        }
        return changed;
    }

    /**
     * Splits {@code region} between clusters of its entities. Timing-based splitting only runs
     * after a parallel pass, so without this a single crowded region would never parallelize.
     *
     * @param cx chunk x of each entity in the region
     * @param cz chunk z of each entity in the region
     * @param minPerSide entities each half must hold away from the new border
     * @return true if the region was split
     */
    public synchronized boolean splitByLoad(Region region, int[] cx, int[] cz, int minPerSide) {
        if (cx.length == 0 || leafCount >= config.effectiveMaxRegions()) {
            return false;
        }
        Node node = root;
        while (!node.isLeaf()) {
            int coord = node.splitX ? region.minCx : region.minCz;
            node = coord <= node.splitCoord ? node.left : node.right;
        }
        if (node.leaf != region) {
            return false;
        }
        int[] sortedX = cx.clone();
        int[] sortedZ = cz.clone();
        java.util.Arrays.sort(sortedX);
        java.util.Arrays.sort(sortedZ);
        boolean xFirst = sortedX[sortedX.length - 1] - sortedX[0] >= sortedZ[sortedZ.length - 1] - sortedZ[0];
        for (int attempt = 0; attempt < 2; attempt++) {
            boolean splitX = (attempt == 0) == xFirst;
            int[] sorted = splitX ? sortedX : sortedZ;
            int low = (splitX ? region.minCx : region.minCz) + config.minRegionChunkSpan - 1;
            int high = (splitX ? region.maxCx : region.maxCz) - config.minRegionChunkSpan;
            if (low > high) {
                continue;
            }
            // Try a border just past and just before every occupied chunk; keep the most even one.
            int best = 0;
            int bestSplit = 0;
            for (int i = 0; i < sorted.length; i++) {
                if (i > 0 && sorted[i] == sorted[i - 1]) {
                    continue;
                }
                for (int candidate : new int[] { sorted[i] + 1, sorted[i] - 2 }) {
                    int split = Math.max(low, Math.min(high, candidate));
                    int below = countBelow(sorted, split);
                    int above = sorted.length - countBelow(sorted, split + 2);
                    int smaller = Math.min(below, above);
                    if (smaller > best) {
                        best = smaller;
                        bestSplit = split;
                    }
                }
            }
            if (best >= Math.max(1, minPerSide)) {
                applySplit(node, splitX, bestSplit);
                refreshLeaves();
                return true;
            }
        }
        return false;
    }

    /** Number of values in {@code sorted} strictly lower than {@code limit}. */
    private static int countBelow(int[] sorted, int limit) {
        int lo = 0;
        int hi = sorted.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sorted[mid] < limit) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private void applySplit(Node node, boolean splitX, int splitCoord) {
        Region r = node.leaf;
        Region low = splitX
            ? new Region(nextId.getAndIncrement(), r.minCx, splitCoord, r.minCz, r.maxCz)
            : new Region(nextId.getAndIncrement(), r.minCx, r.maxCx, r.minCz, splitCoord);
        Region high = splitX
            ? new Region(nextId.getAndIncrement(), splitCoord + 1, r.maxCx, r.minCz, r.maxCz)
            : new Region(nextId.getAndIncrement(), r.minCx, r.maxCx, splitCoord + 1, r.maxCz);
        node.splitX = splitX;
        node.splitCoord = splitCoord;
        node.left = new Node(low);
        node.right = new Node(high);
        node.leaf = null;
        leafCount++;
    }

    private boolean evaluateAuto(Node node) {
        if (node.isLeaf()) {
            Region r = node.leaf;
            if (r.ewmaMspt > config.splitMsptThreshold) {
                r.hotTicks++;
                r.coldTicks = 0;
                if (r.hotTicks >= config.hysteresisTicks && leafCount < config.effectiveMaxRegions()) {
                    int midX = r.minCx + (r.maxCx - r.minCx) / 2;
                    int midZ = r.minCz + (r.maxCz - r.minCz) / 2;
                    return trySplitLeaf(node, midX, midZ);
                }
            } else if (r.ewmaMspt < config.mergeMsptThreshold) {
                r.coldTicks++;
                r.hotTicks = 0;
            } else {
                r.hotTicks = 0;
                r.coldTicks = 0;
            }
            return false;
        }

        boolean changed = evaluateAuto(node.left);
        changed |= evaluateAuto(node.right);

        if (!changed
            && node != root
            && node != root.left
            && node != root.right
            && node.left.isLeaf()
            && node.right.isLeaf()) {
            Region a = node.left.leaf;
            Region b = node.right.leaf;
            if (leafCount > config.initialRegions
                && a.coldTicks >= config.hysteresisTicks
                && b.coldTicks >= config.hysteresisTicks
                && (a.ewmaMspt + b.ewmaMspt) < config.splitMsptThreshold * 0.75
                && a.lastActiveChunkCount + b.lastActiveChunkCount < config.entityParallelThreshold) {
                node.leaf = new Region(
                    nextId.getAndIncrement(),
                    Math.min(a.minCx, b.minCx),
                    Math.max(a.maxCx, b.maxCx),
                    Math.min(a.minCz, b.minCz),
                    Math.max(a.maxCz, b.maxCz)
                );
                node.left = null;
                node.right = null;
                leafCount--;
                return true;
            }
        }
        return changed;
    }

    /** Records an idle pass so that splits which are no longer needed can merge back. */
    public synchronized void idle() {
        for (Region r : cachedLeaves) {
            r.recordTickSample(0.0, 0L);
        }
        rebalanceAuto();
    }

    private boolean evaluateNode(Node node, int pivotCx, int pivotCz, int targetRegionId) {
        if (node.isLeaf()) {
            if (node.leaf.id == targetRegionId && cachedLeaves.size() < config.effectiveMaxRegions()) {
                return trySplitLeaf(node, pivotCx, pivotCz);
            }
            return false;
        }
        return evaluateNode(node.left, pivotCx, pivotCz, targetRegionId)
            || evaluateNode(node.right, pivotCx, pivotCz, targetRegionId);
    }

    private boolean trySplitLeaf(Node node, int pivotCx, int pivotCz) {
        Region r = node.leaf;
        int minSpan = config.minRegionChunkSpan;
        boolean canSplitX = r.spanX() >= minSpan * 2;
        boolean canSplitZ = r.spanZ() >= minSpan * 2;
        if (!canSplitX && !canSplitZ) {
            return false;
        }
        boolean splitX = canSplitX && (!canSplitZ || r.spanX() >= r.spanZ());
        int low = (splitX ? r.minCx : r.minCz) + minSpan - 1;
        int high = (splitX ? r.maxCx : r.maxCz) - minSpan;
        applySplit(node, splitX, Math.max(low, Math.min(high, splitX ? pivotCx : pivotCz)));
        return true;
    }

    private void refreshLeaves() {
        List<Region> list = new ArrayList<>();
        collectLeaves(this.root, list);
        this.cachedLeaves = Collections.unmodifiableList(list);
    }

    private void collectLeaves(Node n, List<Region> out) {
        if (n.isLeaf()) {
            out.add(n.leaf);
        } else {
            collectLeaves(n.left, out);
            collectLeaves(n.right, out);
        }
    }

    public static final class Region {
        public final int id;
        public final int minCx;
        public final int maxCx;
        public final int minCz;
        public final int maxCz;
        private volatile double ewmaMspt = 0.0;
        private int hotTicks = 0;
        private int coldTicks = 0;
        private volatile long lastActiveChunkCount = 0L;

        Region(int id, int minCx, int maxCx, int minCz, int maxCz) {
            this.id = id;
            this.minCx = minCx;
            this.maxCx = maxCx;
            this.minCz = minCz;
            this.maxCz = maxCz;
        }

        public boolean containsChunk(int cx, int cz) {
            return cx >= this.minCx && cx <= this.maxCx && cz >= this.minCz && cz <= this.maxCz;
        }

        /**
         * Returns true if (cx, cz) is at least 1 chunk away from any active region split boundary,
         * providing a 16-block isolation moat between parallel worker regions.
         */
        public boolean isInteriorChunk(int cx, int cz) {
            boolean xOk = (this.minCx <= -WORLD_CHUNK_LIMIT || cx > this.minCx)
                && (this.maxCx >= WORLD_CHUNK_LIMIT || cx < this.maxCx);
            boolean zOk = (this.minCz <= -WORLD_CHUNK_LIMIT || cz > this.minCz)
                && (this.maxCz >= WORLD_CHUNK_LIMIT || cz < this.maxCz);
            return xOk && zOk;
        }

        public void recordTickSample(double ms, long activeChunks) {
            double cur = this.ewmaMspt;
            this.ewmaMspt = cur == 0.0 ? ms : 0.9 * cur + 0.1 * ms;
            this.lastActiveChunkCount = activeChunks;
        }

        public double getEwmaMspt() {
            return this.ewmaMspt;
        }

        public long getLastActiveChunkCount() {
            return this.lastActiveChunkCount;
        }

        public int spanX() {
            return this.maxCx - this.minCx + 1;
        }

        public int spanZ() {
            return this.maxCz - this.minCz + 1;
        }

        @Override
        public String toString() {
            return "Region#" + id + "[" + minCx + ".." + maxCx + ", " + minCz + ".." + maxCz
                + " | " + String.format("%.2fms", ewmaMspt) + "]";
        }
    }

    private static final class Node {
        boolean splitX;
        int splitCoord;
        Node left;
        Node right;
        Region leaf;

        Node(Region leaf) {
            this.leaf = leaf;
        }

        Node(boolean splitX, int splitCoord, Node left, Node right) {
            this.splitX = splitX;
            this.splitCoord = splitCoord;
            this.left = left;
            this.right = right;
        }

        boolean isLeaf() {
            return this.leaf != null;
        }
    }
}
