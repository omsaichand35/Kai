package companion;

import java.util.*;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Maintains a 16-chunk-radius spatial index of loaded chunks and runs
 * expanding-ring, palette-pruned, branch-and-bound, and 3D BFS cluster
 * algorithms to locate any block type without force-loading chunks.
 */
final class Survey {
    static final int CHUNK_RADIUS = 16;
    private static final int STALE_NEAR_TICKS = 40;
    private static final int STALE_FAR_TICKS = 600;
    private static final int MAX_CLUSTER_BFS = 64;
    private static final double LARGE_CLUSTER_SEP_SQ = 24.0 * 24.0;

    interface BlockCounter {
        void accept(Block block, int count);
    }

    interface ChunkReader {
        String dimension();
        int minSectionY();
        int sectionCount();
        boolean hasChunk(int cx, int cz);
        boolean isSectionAirOnly(int cx, int cz, int sectionIndex);
        boolean sectionMaybeHas(int cx, int cz, int sectionIndex, Predicate<BlockState> predicate);
        void countSectionBlocks(int cx, int cz, int sectionIndex, BlockCounter counter);
        BlockState blockState(int cx, int cz, int sectionIndex, int lx, int ly, int lz);
        int surfaceY(int cx, int cz, int lx, int lz);
    }

    record Match(BlockPos pos, Block block, double distance, int clusterSize, boolean largeCluster, boolean exposed) {}

    record SearchResult(
        List<Match> matches,
        int loadedChunksChecked,
        int chunksPruned,
        int sectionsScanned,
        int sectionsPruned
    ) {}

    record Summary(
        int indexedChunks,
        int loadedChunksInRange,
        int totalBlocks,
        Map<Block, Integer> totals
    ) {}

    private static final class ChunkData {
        final long key;
        final int cx, cz;
        final long updatedTick;
        final short[] surfaceY;
        final Map<Block, Integer>[] sectionCounts;
        final Map<Block, Integer> totals;
        boolean dirty;

        ChunkData(long key, int cx, int cz, long updatedTick, short[] surfaceY,
                  Map<Block, Integer>[] sectionCounts, Map<Block, Integer> totals) {
            this.key = key;
            this.cx = cx;
            this.cz = cz;
            this.updatedTick = updatedTick;
            this.surfaceY = surfaceY;
            this.sectionCounts = sectionCounts;
            this.totals = totals;
        }
    }

    private String currentDimension = "";
    private final Map<Long, ChunkData> chunks = new LinkedHashMap<>();
    private final Map<Block, Set<Long>> blockIndex = new HashMap<>();

    static ChunkReader serverReader(ServerLevel level) {
        ServerChunkCache cache = level.getChunkSource();
        String dim = level.dimension().identifier().toString();
        int minSy = level.getMinSectionY();
        int secCount = level.getSectionsCount();
        return new ChunkReader() {
            private long lastKey = ChunkPos.INVALID_CHUNK_POS;
            private LevelChunk lastChunk;

            private LevelChunk chunk(int cx, int cz) {
                long key = ChunkPos.pack(cx, cz);
                if (key == lastKey) return lastChunk;
                lastKey = key;
                lastChunk = cache.getChunkNow(cx, cz);
                return lastChunk;
            }

            @Override public String dimension() { return dim; }
            @Override public int minSectionY() { return minSy; }
            @Override public int sectionCount() { return secCount; }

            @Override public boolean hasChunk(int cx, int cz) { return chunk(cx, cz) != null; }

            @Override
            public boolean isSectionAirOnly(int cx, int cz, int sectionIndex) {
                LevelChunk c = chunk(cx, cz);
                if (c == null) return true;
                LevelChunkSection[] secs = c.getSections();
                if (sectionIndex < 0 || sectionIndex >= secs.length) return true;
                LevelChunkSection s = secs[sectionIndex];
                return s == null || s.hasOnlyAir();
            }

            @Override
            public boolean sectionMaybeHas(int cx, int cz, int sectionIndex, Predicate<BlockState> predicate) {
                LevelChunk c = chunk(cx, cz);
                if (c == null) return false;
                LevelChunkSection[] secs = c.getSections();
                if (sectionIndex < 0 || sectionIndex >= secs.length) return false;
                LevelChunkSection s = secs[sectionIndex];
                return s != null && !s.hasOnlyAir() && s.maybeHas(predicate);
            }

            @Override
            public void countSectionBlocks(int cx, int cz, int sectionIndex, BlockCounter counter) {
                LevelChunk c = chunk(cx, cz);
                if (c == null) return;
                LevelChunkSection[] secs = c.getSections();
                if (sectionIndex < 0 || sectionIndex >= secs.length) return;
                LevelChunkSection s = secs[sectionIndex];
                if (s == null || s.hasOnlyAir()) return;
                s.getStates().count((state, n) -> {
                    Block b = state.getBlock();
                    if (!isAir(b)) counter.accept(b, n);
                });
            }

            @Override
            public BlockState blockState(int cx, int cz, int sectionIndex, int lx, int ly, int lz) {
                LevelChunk c = chunk(cx, cz);
                if (c == null) return Blocks.AIR.defaultBlockState();
                LevelChunkSection[] secs = c.getSections();
                if (sectionIndex < 0 || sectionIndex >= secs.length) return Blocks.AIR.defaultBlockState();
                LevelChunkSection s = secs[sectionIndex];
                return s == null ? Blocks.AIR.defaultBlockState() : s.getBlockState(lx, ly, lz);
            }

            @Override
            public int surfaceY(int cx, int cz, int lx, int lz) {
                LevelChunk c = chunk(cx, cz);
                if (c == null) return minSy << 4;
                return c.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, lx, lz);
            }
        };
    }

    private static boolean isAir(Block block) {
        return block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR;
    }

    void clear() {
        chunks.clear();
        blockIndex.clear();
        currentDimension = "";
    }

    int cachedChunkCount() {
        return chunks.size();
    }

    void invalidate(BlockPos pos) {
        long key = ChunkPos.pack(pos);
        ChunkData data = chunks.get(key);
        if (data != null) data.dirty = true;
    }

    private void ensureDimension(String dimension) {
        if (!currentDimension.equals(dimension)) {
            chunks.clear();
            blockIndex.clear();
            currentDimension = dimension;
        }
    }

    private void evictOutside(int centerCx, int centerCz, int radius) {
        Iterator<Map.Entry<Long, ChunkData>> it = chunks.entrySet().iterator();
        while (it.hasNext()) {
            ChunkData data = it.next().getValue();
            if (Math.max(Math.abs(data.cx - centerCx), Math.abs(data.cz - centerCz)) > radius) {
                removeFromIndex(data);
                it.remove();
            }
        }
    }

    private void removeFromIndex(ChunkData data) {
        for (Block b : data.totals.keySet()) {
            Set<Long> keys = blockIndex.get(b);
            if (keys != null) {
                keys.remove(data.key);
                if (keys.isEmpty()) blockIndex.remove(b);
            }
        }
    }

    private void addToIndex(ChunkData data) {
        for (Block b : data.totals.keySet()) {
            blockIndex.computeIfAbsent(b, k -> new HashSet<>()).add(data.key);
        }
    }

    private ChunkData captureChunk(ChunkReader reader, int cx, int cz, long tick) {
        int count = reader.sectionCount();
        @SuppressWarnings("unchecked")
        Map<Block, Integer>[] sectionCounts = (Map<Block, Integer>[]) new Map[count];
        Map<Block, Integer> totals = new HashMap<>();
        for (int sIdx = 0; sIdx < count; sIdx++) {
            if (reader.isSectionAirOnly(cx, cz, sIdx)) continue;
            Map<Block, Integer> map = new HashMap<>();
            reader.countSectionBlocks(cx, cz, sIdx, (block, n) -> {
                map.merge(block, n, Integer::sum);
                totals.merge(block, n, Integer::sum);
            });
            if (!map.isEmpty()) sectionCounts[sIdx] = map;
        }
        short[] heights = new short[256];
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                heights[(lz << 4) | lx] = (short) reader.surfaceY(cx, cz, lx, lz);
            }
        }
        long key = ChunkPos.pack(cx, cz);
        ChunkData old = chunks.get(key);
        if (old != null) removeFromIndex(old);
        ChunkData fresh = new ChunkData(key, cx, cz, tick, heights, sectionCounts, totals);
        chunks.put(key, fresh);
        addToIndex(fresh);
        return fresh;
    }

    void maintain(ChunkReader reader, BlockPos center, long tick, int chunkBudget) {
        maintain(reader, center, tick, chunkBudget, CHUNK_RADIUS);
    }

    /**
     * Incrementally refreshes up to {@code chunkBudget} loaded chunks in expanding
     * Chebyshev rings around {@code center} within {@code maxRadius} (capped at {@link #CHUNK_RADIUS}).
     */
    void maintain(ChunkReader reader, BlockPos center, long tick, int chunkBudget, int maxRadius) {
        int radius = Math.max(1, Math.min(CHUNK_RADIUS, maxRadius));
        ensureDimension(reader.dimension());
        int centerCx = SectionPos.blockToSectionCoord(center.getX());
        int centerCz = SectionPos.blockToSectionCoord(center.getZ());
        evictOutside(centerCx, centerCz, radius);
        if (chunkBudget <= 0) return;

        int remaining = chunkBudget;
        for (int ring = 0; ring <= radius && remaining > 0; ring++) {
            long staleAge = ring <= 1 ? STALE_NEAR_TICKS : STALE_FAR_TICKS;
            for (ChunkPos cp : ringChunks(centerCx, centerCz, ring)) {
                if (!reader.hasChunk(cp.x(), cp.z())) {
                    ChunkData old = chunks.remove(cp.pack());
                    if (old != null) removeFromIndex(old);
                    continue;
                }
                ChunkData existing = chunks.get(cp.pack());
                if (existing == null || existing.dirty || (tick - existing.updatedTick) >= staleAge) {
                    captureChunk(reader, cp.x(), cp.z(), tick);
                    if (--remaining <= 0) break;
                }
            }
        }
    }

    /**
     * Builds or refreshes all loaded chunks within 16 chunks and aggregates block counts.
     */
    Summary summarize(ChunkReader reader, BlockPos center, long tick) {
        maintain(reader, center, tick, (CHUNK_RADIUS * 2 + 1) * (CHUNK_RADIUS * 2 + 1));
        int centerCx = SectionPos.blockToSectionCoord(center.getX());
        int centerCz = SectionPos.blockToSectionCoord(center.getZ());
        int loaded = 0;
        int totalBlocks = 0;
        Map<Block, Integer> aggregate = new HashMap<>();
        for (int ring = 0; ring <= CHUNK_RADIUS; ring++) {
            for (ChunkPos cp : ringChunks(centerCx, centerCz, ring)) {
                if (!reader.hasChunk(cp.x(), cp.z())) continue;
                loaded++;
                ChunkData data = chunks.get(cp.pack());
                if (data == null) continue;
                for (var entry : data.totals.entrySet()) {
                    aggregate.merge(entry.getKey(), entry.getValue(), Integer::sum);
                    totalBlocks += entry.getValue();
                }
            }
        }
        return new Summary(chunks.size(), loaded, totalBlocks, aggregate);
    }

    /**
     * Searches loaded chunks within {@link #CHUNK_RADIUS} using:
     * 1) Expanding Chebyshev rings with Euclidean lower-bound early exit
     * 2) Cached section index / PalettedContainer.maybeHas pruning
     * 3) Best-first section ordering + 3D BFS cluster/vein aggregation
     */
    SearchResult findNearest(ChunkReader reader, BlockPos origin, BlockQuery query, long tick, int maxResults) {
        if (query.isEmpty() || maxResults <= 0) return new SearchResult(List.of(), 0, 0, 0, 0);
        ensureDimension(reader.dimension());
        int centerCx = SectionPos.blockToSectionCoord(origin.getX());
        int centerCz = SectionPos.blockToSectionCoord(origin.getZ());
        evictOutside(centerCx, centerCz, CHUNK_RADIUS);

        // Max-heap by distanceSquared so root holds current worst kept cluster for branch-and-bound.
        PriorityQueue<Match> heap = new PriorityQueue<>(maxResults + 1,
                Comparator.comparingDouble(Match::distance).reversed());
        Set<BlockPos> visited = new HashSet<>();
        List<BlockPos> largeAnchors = new ArrayList<>();

        int loadedChunks = 0;
        int chunksPruned = 0;
        int sectionsScanned = 0;
        int sectionsPruned = 0;
        double boundSq = Double.POSITIVE_INFINITY;

        for (int ring = 0; ring <= CHUNK_RADIUS; ring++) {
            if (heap.size() >= maxResults && minRingHorizDistSq(origin, centerCx, centerCz, ring) >= boundSq) {
                break;
            }
            List<ChunkPos> ringList = sortedRingChunks(origin, centerCx, centerCz, ring);

            for (ChunkPos cp : ringList) {
                double chunkDistSq = minChunkHorizDistSq(origin, cp.x(), cp.z());
                if (heap.size() >= maxResults && chunkDistSq >= boundSq) {
                    chunksPruned++;
                    continue;
                }
                if (!reader.hasChunk(cp.x(), cp.z())) continue;
                loadedChunks++;

                ChunkData cached = chunks.get(cp.pack());
                boolean useCache = cached != null && !cached.dirty && ring > 1 && (tick - cached.updatedTick) < STALE_FAR_TICKS;
                if (useCache && !chunkContainsAny(cached, query)) {
                    chunksPruned++;
                    sectionsPruned += reader.sectionCount();
                    continue;
                }

                List<Integer> candidateSections = new ArrayList<>();
                int secCount = reader.sectionCount();
                int minSy = reader.minSectionY();
                for (int sIdx = 0; sIdx < secCount; sIdx++) {
                    if (reader.isSectionAirOnly(cp.x(), cp.z(), sIdx)) {
                        sectionsPruned++;
                        continue;
                    }
                    if (useCache) {
                        Map<Block, Integer> secMap = cached.sectionCounts[sIdx];
                        if (secMap == null || !sectionMapMatches(secMap, query)) {
                            sectionsPruned++;
                            continue;
                        }
                    } else if (!reader.sectionMaybeHas(cp.x(), cp.z(), sIdx, query.statePredicate())) {
                        sectionsPruned++;
                        continue;
                    }
                    candidateSections.add(sIdx);
                }
                if (candidateSections.isEmpty()) {
                    chunksPruned++;
                    continue;
                }

                candidateSections.sort(Comparator.comparingDouble(
                        sIdx -> minSectionDistSq(origin, cp.x(), minSy + sIdx, cp.z())));

                int baseX = cp.getMinBlockX();
                int baseZ = cp.getMinBlockZ();
                boolean cacheStaleDetected = false;

                for (int sIdx : candidateSections) {
                    if (heap.size() >= maxResults && minSectionDistSq(origin, cp.x(), minSy + sIdx, cp.z()) >= boundSq) {
                        sectionsPruned++;
                        continue;
                    }
                    sectionsScanned++;
                    int baseY = (minSy + sIdx) << 4;
                    boolean matchedInSection = false;

                    for (int ly = 0; ly < 16; ly++) {
                        int wy = baseY + ly;
                        double dy = wy - origin.getY();
                        double dySq = dy * dy;
                        if (heap.size() >= maxResults && dySq >= boundSq) continue;

                        for (int lz = 0; lz < 16; lz++) {
                            int wz = baseZ + lz;
                            double dz = wz - origin.getZ();
                            double dyzSq = dySq + dz * dz;
                            if (heap.size() >= maxResults && dyzSq >= boundSq) continue;

                            for (int lx = 0; lx < 16; lx++) {
                                int wx = baseX + lx;
                                double dx = wx - origin.getX();
                                double distSq = dyzSq + dx * dx;
                                if (heap.size() >= maxResults && distSq >= boundSq) continue;

                                BlockState state = reader.blockState(cp.x(), cp.z(), sIdx, lx, ly, lz);
                                if (!query.matchesState(state)) continue;
                                matchedInSection = true;

                                BlockPos pos = new BlockPos(wx, wy, wz);
                                if (visited.contains(pos)) continue;
                                if (query.exposedOnly && !isExposed(reader, pos)) continue;
                                if (nearLargeAnchor(pos, largeAnchors)) continue;

                                Cluster cluster = exploreCluster(reader, pos, origin, query, visited);
                                if (cluster.large) largeAnchors.add(cluster.anchor);
                                if (query.exposedOnly && !cluster.exposed) continue;

                                double dSq = cluster.distSq;
                                if (heap.size() >= maxResults && dSq >= boundSq) continue;

                                Match m = new Match(cluster.anchor, cluster.block, Math.sqrt(dSq),
                                        cluster.size, cluster.large, cluster.exposed);
                                heap.add(m);
                                if (heap.size() > maxResults) heap.poll();
                                if (heap.size() >= maxResults) {
                                    double worst = heap.peek().distance();
                                    boundSq = worst * worst;
                                }
                            }
                        }
                    }

                    if (useCache && !matchedInSection) cacheStaleDetected = true;
                }
                if (cacheStaleDetected && cached != null) cached.dirty = true;
            }
        }

        List<Match> sorted = new ArrayList<>(heap);
        sorted.sort(Comparator.comparingDouble(Match::distance));
        return new SearchResult(sorted, loadedChunks, chunksPruned, sectionsScanned, sectionsPruned);
    }

    /**
     * Fast curiosity scan restricted strictly to already-indexed cached chunks in this Survey.
     * Avoids scanning unindexed terrain and completes in sub-millisecond time for background callouts.
     */
    List<Match> findIndexedNearby(ChunkReader reader, BlockPos origin, BlockQuery query,
                                  int maxChunkRadius, int maxResults, boolean onlyExposed) {
        if (reader == null || origin == null || query == null || query.isEmpty() || maxResults <= 0 || chunks.isEmpty()) {
            return List.of();
        }
        int radius = Math.max(1, Math.min(CHUNK_RADIUS, maxChunkRadius));
        int centerCx = SectionPos.blockToSectionCoord(origin.getX());
        int centerCz = SectionPos.blockToSectionCoord(origin.getZ());

        var candidates = new ArrayList<ChunkData>();
        for (ChunkData data : chunks.values()) {
            if (!data.dirty && Math.max(Math.abs(data.cx - centerCx), Math.abs(data.cz - centerCz)) <= radius
                    && reader.hasChunk(data.cx, data.cz) && chunkContainsAny(data, query)) {
                candidates.add(data);
            }
        }
        if (candidates.isEmpty()) return List.of();
        candidates.sort(Comparator.comparingDouble(d -> minChunkHorizDistSq(origin, d.cx, d.cz)));

        var best = new ArrayList<Match>();
        int minSy = reader.minSectionY();
        int secCount = reader.sectionCount();
        for (ChunkData data : candidates) {
            if (best.size() >= maxResults) {
                double worstDist = best.get(best.size() - 1).distance();
                if (minChunkHorizDistSq(origin, data.cx, data.cz) >= worstDist * worstDist) break;
            }
            for (int sIdx = 0; sIdx < Math.min(secCount, data.sectionCounts.length); sIdx++) {
                Map<Block, Integer> secMap = data.sectionCounts[sIdx];
                if (secMap == null || !sectionMapMatches(secMap, query)) continue;
                int baseY = (minSy + sIdx) << 4;
                int baseX = data.cx << 4;
                int baseZ = data.cz << 4;
                for (int ly = 0; ly < 16; ly++) {
                    for (int lz = 0; lz < 16; lz++) {
                        for (int lx = 0; lx < 16; lx++) {
                            BlockState state = reader.blockState(data.cx, data.cz, sIdx, lx, ly, lz);
                            if (!query.matchesState(state)) continue;
                            BlockPos pos = new BlockPos(baseX + lx, baseY + ly, baseZ + lz);
                            if (onlyExposed && !isExposed(reader, pos)) continue;
                            double d = Math.sqrt(distSq(origin, pos));
                            best.add(new Match(pos, state.getBlock(), d, 1, false, !onlyExposed ? isExposed(reader, pos) : true));
                            best.sort(Comparator.comparingDouble(Match::distance));
                            if (best.size() > maxResults) best.remove(best.size() - 1);
                        }
                    }
                }
            }
        }
        return best;
    }

    /**
     * Locates natural trees within {@code maxChunkRadius} (up to {@link #CHUNK_RADIUS})
     * by scanning palette-pruned log sections and validating with {@link Forest#tree}.
     */
    List<Forest.Tree> findTrees(ChunkReader reader, BlockPos origin, int maxChunkRadius, int maxTrees) {
        int radius = Math.min(CHUNK_RADIUS, Math.max(1, maxChunkRadius));
        int centerCx = SectionPos.blockToSectionCoord(origin.getX());
        int centerCz = SectionPos.blockToSectionCoord(origin.getZ());
        BlockQuery logQuery = BlockQuery.ofBlocks("logs", Wood.RECIPES.keySet(), false);

        List<Forest.Tree> trees = new ArrayList<>();
        Set<BlockPos> checkedRoots = new HashSet<>();
        int minSy = reader.minSectionY();
        int secCount = reader.sectionCount();

        for (int ring = 0; ring <= radius && trees.size() < maxTrees; ring++) {
            List<ChunkPos> ringList = sortedRingChunks(origin, centerCx, centerCz, ring);

            for (ChunkPos cp : ringList) {
                if (trees.size() >= maxTrees) break;
                if (!reader.hasChunk(cp.x(), cp.z())) continue;

                for (int sIdx = 0; sIdx < secCount && trees.size() < maxTrees; sIdx++) {
                    if (!reader.sectionMaybeHas(cp.x(), cp.z(), sIdx, logQuery.statePredicate())) continue;
                    int baseY = (minSy + sIdx) << 4;
                    int baseX = cp.getMinBlockX();
                    int baseZ = cp.getMinBlockZ();

                    for (int ly = 0; ly < 16 && trees.size() < maxTrees; ly++) {
                        for (int lz = 0; lz < 16 && trees.size() < maxTrees; lz++) {
                            for (int lx = 0; lx < 16 && trees.size() < maxTrees; lx++) {
                                BlockState state = reader.blockState(cp.x(), cp.z(), sIdx, lx, ly, lz);
                                if (!Wood.RECIPES.containsKey(state.getBlock())) continue;

                                BlockPos spot = new BlockPos(baseX + lx, baseY + ly, baseZ + lz);
                                Block logBlock = state.getBlock();
                                BlockPos root = spot;
                                for (int down = 0; down < 8; down++) {
                                    BlockPos below = root.below();
                                    if (blockAt(reader, below.getX(), below.getY(), below.getZ()).getBlock() != logBlock) break;
                                    root = below;
                                }
                                if (!checkedRoots.add(root)) continue;
                                if (!hasChunksAround(reader, root)) continue;

                                Forest.Tree tree = Forest.tree(root, p -> blockAt(reader, p.getX(), p.getY(), p.getZ()));
                                if (tree != null) trees.add(tree);
                            }
                        }
                    }
                }
            }
        }
        trees.sort(Comparator.comparingDouble(t -> Forest.distance(origin, t.root())));
        return trees;
    }

    String nimSummary(BlockPos center) {
        if (chunks.isEmpty()) return "chunks=0";
        int centerCx = SectionPos.blockToSectionCoord(center.getX());
        int centerCz = SectionPos.blockToSectionCoord(center.getZ());
        int inRange = 0;
        int logs = 0, coal = 0, iron = 0, copper = 0, gold = 0, diamond = 0, chests = 0;
        for (ChunkData data : chunks.values()) {
            if (Math.max(Math.abs(data.cx - centerCx), Math.abs(data.cz - centerCz)) > CHUNK_RADIUS) continue;
            inRange++;
            for (var e : data.totals.entrySet()) {
                Block b = e.getKey();
                int count = e.getValue();
                if (Wood.RECIPES.containsKey(b)) logs += count;
                else if (b == Blocks.CHEST || b == Blocks.TRAPPED_CHEST || b == Blocks.BARREL) chests += count;
                else if (b == Blocks.COAL_ORE || b == Blocks.DEEPSLATE_COAL_ORE) coal += count;
                else if (b == Blocks.IRON_ORE || b == Blocks.DEEPSLATE_IRON_ORE) iron += count;
                else if (b == Blocks.COPPER_ORE || b == Blocks.DEEPSLATE_COPPER_ORE) copper += count;
                else if (b == Blocks.GOLD_ORE || b == Blocks.DEEPSLATE_GOLD_ORE || b == Blocks.NETHER_GOLD_ORE) gold += count;
                else if (b == Blocks.DIAMOND_ORE || b == Blocks.DEEPSLATE_DIAMOND_ORE) diamond += count;
            }
        }
        int ores = coal + iron + copper + gold + diamond;
        return "chunks16=" + inRange + "(logs=" + logs + ",ores=" + ores
            + "[coal=" + coal + ",iron=" + iron + ",copper=" + copper + ",gold=" + gold + ",diamond=" + diamond
            + "],chests=" + chests + ")";
    }

    Map<Block, Integer> indexedCountsNear(BlockPos center) {
        if (chunks.isEmpty() || center == null) return Map.of();
        int centerCx = SectionPos.blockToSectionCoord(center.getX());
        int centerCz = SectionPos.blockToSectionCoord(center.getZ());
        var counts = new HashMap<Block, Integer>();
        for (ChunkData data : chunks.values()) {
            if (Math.max(Math.abs(data.cx - centerCx), Math.abs(data.cz - centerCz)) > CHUNK_RADIUS) continue;
            for (var e : data.totals.entrySet()) {
                counts.merge(e.getKey(), e.getValue(), Integer::sum);
            }
        }
        return counts;
    }

    /**
     * Summarizes approximate vertical band (Y and relative offset) of nearest scanned ore sections
     * within 16 chunks without exposing X/Z world coordinates.
     */
    String oreDepthHints(BlockPos center, int minSectionY) {
        if (chunks.isEmpty()) return "none";
        int centerCx = SectionPos.blockToSectionCoord(center.getX());
        int centerCz = SectionPos.blockToSectionCoord(center.getZ());
        String[] keys = {"coal", "iron", "copper", "gold", "diamond"};
        double[] bestDistSq = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
        int[] bestY = new int[5];

        for (ChunkData data : chunks.values()) {
            if (Math.max(Math.abs(data.cx - centerCx), Math.abs(data.cz - centerCz)) > CHUNK_RADIUS) continue;
            int mx = (data.cx << 4) + 8;
            int mz = (data.cz << 4) + 8;
            for (int sIdx = 0; sIdx < data.sectionCounts.length; sIdx++) {
                Map<Block, Integer> sec = data.sectionCounts[sIdx];
                if (sec == null || sec.isEmpty()) continue;
                int my = ((minSectionY + sIdx) << 4) + 8;
                double ddx = mx - center.getX(), ddy = my - center.getY(), ddz = mz - center.getZ();
                double dSq = ddx * ddx + ddy * ddy + ddz * ddz;
                for (Block b : sec.keySet()) {
                    int idx = oreCategoryIndex(b);
                    if (idx >= 0 && dSq < bestDistSq[idx]) {
                        bestDistSq[idx] = dSq;
                        bestY[idx] = my;
                    }
                }
            }
        }
        var parts = new ArrayList<String>();
        for (int i = 0; i < keys.length; i++) {
            if (bestDistSq[i] == Double.POSITIVE_INFINITY) continue;
            int dy = bestY[i] - center.getY();
            String dir = Math.abs(dy) <= 4 ? "level" : (dy < 0 ? Math.abs(dy) + " down" : dy + " up");
            parts.add(keys[i] + ":Y~" + bestY[i] + "(" + dir + ")");
        }
        return parts.isEmpty() ? "none" : String.join(", ", parts);
    }

    private static int oreCategoryIndex(Block b) {
        if (b == Blocks.COAL_ORE || b == Blocks.DEEPSLATE_COAL_ORE) return 0;
        if (b == Blocks.IRON_ORE || b == Blocks.DEEPSLATE_IRON_ORE) return 1;
        if (b == Blocks.COPPER_ORE || b == Blocks.DEEPSLATE_COPPER_ORE) return 2;
        if (b == Blocks.GOLD_ORE || b == Blocks.DEEPSLATE_GOLD_ORE || b == Blocks.NETHER_GOLD_ORE) return 3;
        if (b == Blocks.DIAMOND_ORE || b == Blocks.DEEPSLATE_DIAMOND_ORE) return 4;
        return -1;
    }

    private record Cluster(BlockPos anchor, Block block, double distSq, int size, boolean large, boolean exposed) {}

    private static Cluster exploreCluster(ChunkReader reader, BlockPos start, BlockPos origin,
                                          BlockQuery query, Set<BlockPos> visited) {
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(start);
        visited.add(start);

        BlockPos bestAnchor = start;
        Block anchorBlock = blockAt(reader, start.getX(), start.getY(), start.getZ()).getBlock();
        double bestDistSq = distSq(origin, start);
        boolean anyExposed = isExposed(reader, start);
        BlockPos bestExposedAnchor = anyExposed ? start : null;
        double bestExposedDistSq = anyExposed ? bestDistSq : Double.POSITIVE_INFINITY;
        int size = 0;

        while (!queue.isEmpty() && size < MAX_CLUSTER_BFS) {
            BlockPos cur = queue.removeFirst();
            size++;

            double dSq = distSq(origin, cur);
            boolean exp = isExposed(reader, cur);
            if (exp) {
                anyExposed = true;
                if (dSq < bestExposedDistSq) {
                    bestExposedDistSq = dSq;
                    bestExposedAnchor = cur;
                }
            }
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                bestAnchor = cur;
                anchorBlock = blockAt(reader, cur.getX(), cur.getY(), cur.getZ()).getBlock();
            }

            if (size >= MAX_CLUSTER_BFS) break;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        BlockPos next = cur.offset(dx, dy, dz);
                        if (visited.contains(next)) continue;
                        if (Math.abs(SectionPos.blockToSectionCoord(next.getX()) - SectionPos.blockToSectionCoord(origin.getX())) > CHUNK_RADIUS
                                || Math.abs(SectionPos.blockToSectionCoord(next.getZ()) - SectionPos.blockToSectionCoord(origin.getZ())) > CHUNK_RADIUS) {
                            continue;
                        }
                        BlockState ns = blockAt(reader, next.getX(), next.getY(), next.getZ());
                        if (!query.matchesState(ns)) continue;
                        visited.add(next);
                        queue.addLast(next);
                    }
                }
            }
        }

        boolean large = !queue.isEmpty() || size >= MAX_CLUSTER_BFS;
        if (query.exposedOnly && bestExposedAnchor != null) {
            Block b = blockAt(reader, bestExposedAnchor.getX(), bestExposedAnchor.getY(), bestExposedAnchor.getZ()).getBlock();
            return new Cluster(bestExposedAnchor, b, bestExposedDistSq, size, large, true);
        }
        return new Cluster(bestAnchor, anchorBlock, bestDistSq, size, large, anyExposed);
    }

    private static boolean nearLargeAnchor(BlockPos pos, List<BlockPos> largeAnchors) {
        for (BlockPos anchor : largeAnchors) {
            if (anchor.distSqr(pos) <= LARGE_CLUSTER_SEP_SQ) return true;
        }
        return false;
    }

    private static boolean isExposed(ChunkReader reader, BlockPos pos) {
        for (Direction d : Direction.values()) {
            BlockPos adj = pos.relative(d);
            BlockState s = blockAt(reader, adj.getX(), adj.getY(), adj.getZ());
            if (s.isAir() || s.canBeReplaced() || !s.getFluidState().isEmpty()) return true;
        }
        return false;
    }

    private static boolean hasChunksAround(ChunkReader reader, BlockPos root) {
        int minCx = SectionPos.blockToSectionCoord(root.getX() - 2);
        int maxCx = SectionPos.blockToSectionCoord(root.getX() + 2);
        int minCz = SectionPos.blockToSectionCoord(root.getZ() - 2);
        int maxCz = SectionPos.blockToSectionCoord(root.getZ() + 2);
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!reader.hasChunk(cx, cz)) return false;
            }
        }
        return true;
    }

    static BlockState blockAt(ChunkReader reader, int x, int y, int z) {
        int sy = SectionPos.blockToSectionCoord(y);
        int sIdx = sy - reader.minSectionY();
        if (sIdx < 0 || sIdx >= reader.sectionCount()) return Blocks.AIR.defaultBlockState();
        int cx = SectionPos.blockToSectionCoord(x);
        int cz = SectionPos.blockToSectionCoord(z);
        if (!reader.hasChunk(cx, cz)) return Blocks.AIR.defaultBlockState();
        return reader.blockState(cx, cz, sIdx, x & 15, y & 15, z & 15);
    }

    private static boolean chunkContainsAny(ChunkData data, BlockQuery query) {
        for (Block b : data.totals.keySet()) {
            if (query.matches(b)) return true;
        }
        return false;
    }

    private static boolean sectionMapMatches(Map<Block, Integer> secMap, BlockQuery query) {
        for (Block b : secMap.keySet()) {
            if (query.matches(b)) return true;
        }
        return false;
    }

    private static List<ChunkPos> sortedRingChunks(BlockPos origin, int centerCx, int centerCz, int ring) {
        List<ChunkPos> list = ringChunks(centerCx, centerCz, ring);
        if (list.size() > 1) list.sort(Comparator.comparingDouble(cp -> minChunkHorizDistSq(origin, cp.x(), cp.z())));
        return list;
    }

    private static List<ChunkPos> ringChunks(int centerCx, int centerCz, int ring) {
        if (ring == 0) return List.of(new ChunkPos(centerCx, centerCz));
        List<ChunkPos> list = new ArrayList<>(ring * 8);
        for (int dx = -ring; dx <= ring; dx++) {
            list.add(new ChunkPos(centerCx + dx, centerCz - ring));
            list.add(new ChunkPos(centerCx + dx, centerCz + ring));
        }
        for (int dz = -ring + 1; dz <= ring - 1; dz++) {
            list.add(new ChunkPos(centerCx - ring, centerCz + dz));
            list.add(new ChunkPos(centerCx + ring, centerCz + dz));
        }
        return list;
    }

    private static double minRingHorizDistSq(BlockPos origin, int centerCx, int centerCz, int ring) {
        if (ring <= 0) return 0;
        int minBoundX = (centerCx - ring) * 16 + 15;
        int maxBoundX = (centerCx + ring) * 16;
        int minBoundZ = (centerCz - ring) * 16 + 15;
        int maxBoundZ = (centerCz + ring) * 16;
        double dx = Math.max(0, Math.min(maxBoundX - origin.getX(), origin.getX() - minBoundX));
        double dz = Math.max(0, Math.min(maxBoundZ - origin.getZ(), origin.getZ() - minBoundZ));
        double m = Math.min(dx, dz);
        return m * m;
    }

    private static double minChunkHorizDistSq(BlockPos origin, int cx, int cz) {
        int minX = cx << 4, maxX = minX + 15;
        int minZ = cz << 4, maxZ = minZ + 15;
        double dx = origin.getX() < minX ? minX - origin.getX() : (origin.getX() > maxX ? origin.getX() - maxX : 0);
        double dz = origin.getZ() < minZ ? minZ - origin.getZ() : (origin.getZ() > maxZ ? origin.getZ() - maxZ : 0);
        return dx * dx + dz * dz;
    }

    private static double minSectionDistSq(BlockPos origin, int cx, int sy, int cz) {
        int minY = sy << 4, maxY = minY + 15;
        double dy = origin.getY() < minY ? minY - origin.getY() : (origin.getY() > maxY ? origin.getY() - maxY : 0);
        return minChunkHorizDistSq(origin, cx, cz) + dy * dy;
    }

    private static double distSq(BlockPos a, BlockPos b) {
        double dx = a.getX() - b.getX();
        double dy = a.getY() - b.getY();
        double dz = a.getZ() - b.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
