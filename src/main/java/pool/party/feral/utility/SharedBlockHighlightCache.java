package pool.party.feral.utility;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Blocks;
import net.minecraft.block.LiquidBlock;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraft.world.chunk.WorldChunk;
import net.minecraft.world.chunk.WorldChunkSection;
import net.minecraft.world.gen.WorldGeneratorType;
import pool.party.feral.module.setting.impl.BlockListSetting;

/** Client-thread index of block candidates. A single section walk services every requested layer. */
public final class SharedBlockHighlightCache {
    private static final Minecraft mc = Minecraft.getInstance();
    private static final SharedBlockHighlightCache INSTANCE = new SharedBlockHighlightCache();
    private static final int ALL_SECTIONS = 0xffff, WATER_CACHE_SIZE = 40;
    private static final int BED_QUERY_LIMIT = 4;
    private static final Comparator<BlockPos> BED_ORDER = Comparator.comparingInt(BlockPos::getX)
            .thenComparingInt(BlockPos::getY)
            .thenComparingInt(BlockPos::getZ);

    private final Map<Long, HighlightChunk> highlights = new HashMap<>();
    private final Map<Long, Set<BlockPos>> blockListByChunk = new ConcurrentHashMap<>();
    private final Map<Long, Set<BlockPos>> bedFootByChunk = new ConcurrentHashMap<>();
    private final Set<Long> scanQueue = new LinkedHashSet<>();
    private final Map<Long, WaterChunk> waterByChunk = new LinkedHashMap<>(32, .75F, true);
    private final Map<World, Set<BlockPos>> coveredWater = new WeakHashMap<>();
    private final Set<UpdateListener> updateListeners = new HashSet<>();
    private World world, waterWorld;
    private BlockListHighlightMatcher blockListMatcher;
    private boolean bedAttached;
    private final List<BedQuery> bedQueries = new ArrayList<>(BED_QUERY_LIMIT);

    private SharedBlockHighlightCache() {}

    public static SharedBlockHighlightCache get() {
        return INSTANCE;
    }

    public void attachBlockList(BlockListSetting setting) {
        this.detachBlockList();
        this.blockListMatcher = new BlockListHighlightMatcher(setting);
    }

    public void detachBlockList() {
        this.blockListMatcher = null;
        this.clearBlockLayer();
    }

    public void attachBed() {
        this.bedAttached = true;
    }

    public void detachBed() {
        this.bedAttached = false;
        this.bedFootByChunk.clear();
        for (HighlightChunk chunk : this.highlights.values()) chunk.clearBeds();
        this.trimHighlightWork();
    }

    private boolean isBlockListActive() {
        return this.blockListMatcher != null && this.blockListMatcher.isActive();
    }

    public boolean anyConsumerActive() {
        return this.bedAttached || this.isBlockListActive();
    }

    public void addUpdateListener(UpdateListener listener) {
        this.updateListeners.add(listener);
    }

    public void removeUpdateListener(UpdateListener listener) {
        this.updateListeners.remove(listener);
    }

    private void useWorld(World world) {
        if (world == this.world) return;
        this.world = world;
        this.highlights.clear();
        this.blockListByChunk.clear();
        this.bedFootByChunk.clear();
        this.scanQueue.clear();
        this.waterByChunk.clear();
        this.bedQueries.clear();
        for (UpdateListener listener : this.updateListeners) listener.onCacheCleared();
    }

    public void onWorldUnload(World world) {
        if (world == this.world) this.useWorld(null);
        if (world == this.waterWorld) this.waterWorld = null;
    }

    public void trackWater(World world) {
        if (this.waterWorld == world) return;
        this.waterWorld = world;
        this.waterByChunk.clear();
        if (world != null) this.useWorld(world);
    }

    public Set<BlockPos> coveredWater(World world) {
        return this.coveredWater.computeIfAbsent(world, ignored -> new HashSet<>());
    }

    public static boolean isWaterSource(BlockState state) {
        return state != null && state.getBlock().getMaterial() == Material.WATER && state.get(LiquidBlock.LEVEL) == 0;
    }

    /** Null means some sections in the current chunk still need to be indexed. */
    public Set<BlockPos> cachedWaterSources(WorldChunk chunk) {
        if (chunk instanceof EmptyChunk) return Collections.emptySet();
        WaterChunk matches = this.waterByChunk.get(key(chunk.chunkX, chunk.chunkZ));
        return matches != null && matches.chunk == chunk && matches.ready == ALL_SECTIONS ? matches.sources : null;
    }

    public Set<BlockPos> waterSources(WorldChunk chunk) {
        Set<BlockPos> indexed = this.cachedWaterSources(chunk);
        if (indexed != null) return indexed;
        long key = key(chunk.chunkX, chunk.chunkZ);
        // A Water Drain miss can finish an already queued highlight scan, not just reuse its results.
        this.scanChunk(chunk, this.scanQueue.remove(key), true, Integer.MAX_VALUE);
        return this.waterByChunk.get(key).sources;
    }

    public void enqueueLoadedChunks() {
        if (mc.world == null || mc.player == null || !this.anyConsumerActive()) return;
        this.useWorld(mc.world);
        int radius = mc.options.viewDistance;
        int cx = (int) Math.floor(mc.player.x) >> 4, cz = (int) Math.floor(mc.player.z) >> 4;
        for (int x = cx - radius; x <= cx + radius; x++) {
            for (int z = cz - radius; z <= cz + radius; z++) {
                WorldChunk chunk = mc.world.getChunkAt(x, z);
                if (!(chunk instanceof EmptyChunk) && this.needsHighlights(chunk)) this.scanQueue.add(key(x, z));
            }
        }
    }

    private boolean needsHighlights(WorldChunk chunk) {
        HighlightChunk matches = this.highlights.get(key(chunk.chunkX, chunk.chunkZ));
        return matches == null
                || matches.chunk != chunk
                || this.bedAttached && matches.bedsReady != ALL_SECTIONS
                || this.isBlockListActive() && matches.blocksReady != ALL_SECTIONS;
    }

    public void tickScan(int maxSections) {
        if (mc.world == null || !this.anyConsumerActive()) return;
        this.useWorld(mc.world);
        while (maxSections > 0 && !this.scanQueue.isEmpty()) {
            Iterator<Long> pending = this.scanQueue.iterator();
            long key = pending.next();
            WorldChunk chunk = mc.world.getChunkAt((int) (key >> 32), (int) key);
            if (!(chunk instanceof EmptyChunk) && this.needsHighlights(chunk)) {
                maxSections -= this.scanChunk(chunk, true, false, maxSections);
                // Finish this chunk first next tick, without retaining partially built sets for every chunk.
                if (this.needsHighlights(chunk)) continue;
            }
            pending.remove();
        }
    }

    public void onBlockListSettingsChanged() {
        if (this.blockListMatcher != null) this.blockListMatcher.beginScanPass();
        this.clearBlockLayer();
        this.enqueueLoadedChunks();
    }

    private void clearBlockLayer() {
        this.blockListByChunk.clear();
        for (HighlightChunk chunk : this.highlights.values()) {
            chunk.blocks = ConcurrentHashMap.newKeySet();
            chunk.blocksReady = 0;
        }
        this.trimHighlightWork();
    }

    private void trimHighlightWork() {
        if (!this.anyConsumerActive()) {
            this.highlights.clear();
            this.scanQueue.clear();
        }
    }

    public void onBlockChanged(World world, BlockPos pos) {
        long key = key(pos.getX() >> 4, pos.getZ() >> 4);
        HighlightChunk highlights = world == this.world ? this.highlights.get(key) : null;
        WaterChunk water = world == this.waterWorld ? this.waterByChunk.get(key) : null;
        Set<BlockPos> covered = this.coveredWater.get(world);
        BlockState state = null;
        if (world == this.world) {
            for (BedQuery query : this.bedQueries) {
                if (!query.contains(pos)) continue;
                if (state == null) state = world.getBlockState(pos);
                query.update(pos, state.getBlock() instanceof BedBlock);
            }
        }
        boolean coveredHere = covered != null && covered.contains(pos);
        boolean notify = world == this.world && !this.updateListeners.isEmpty();
        if (highlights == null && water == null && !coveredHere && !notify) return;
        if (state == null) state = world.getBlockState(pos);
        int section = 1 << (pos.getY() >> 4);
        if (water != null || coveredHere) {
            boolean source = isWaterSource(state);
            if (water != null && (water.ready & section) != 0) setMatch(water.sources, pos, source);
            if (coveredHere && !source) covered.remove(pos);
        }
        if (highlights != null) {
            if ((highlights.blocksReady & section) != 0 && this.isBlockListActive()) {
                boolean match = this.blockListMatcher.matchesBlock(state);
                if (match != highlights.blocks.contains(pos)) {
                    setMatch(highlights.mutableBlocks(), pos, match);
                    publish(this.blockListByChunk, key, highlights.blocks);
                }
            }
            if ((highlights.bedsReady & section) != 0) {
                boolean bed = state.getBlock() instanceof BedBlock;
                setMatch(highlights.beds, pos, bed);
                setMatch(highlights.feet, pos, bed && state.get(BedBlock.PART) == BedBlock.Part.FOOT);
                publish(this.bedFootByChunk, key, highlights.feet);
            }
        }
        if (notify) for (UpdateListener listener : this.updateListeners) listener.onBlockChanged(pos, state);
    }

    /** Called after vanilla has installed the section data, never from the packet receive thread. */
    public void onChunkUpdated(World world, int x, int z, int sections, boolean full) {
        if (sections == 0) return;
        if (world != this.world) {
            if (world != mc.world || !this.anyConsumerActive()) return;
            this.useWorld(world);
        }
        long key = key(x, z);
        this.bedQueries.removeIf(query -> query.intersects(x, z, sections));
        HighlightChunk matches = this.highlights.get(key);
        WaterChunk water = this.waterByChunk.get(key);
        WorldChunk chunk = full || (matches == null && water == null) ? null : world.getChunkAt(x, z);
        if (matches != null) {
            if (full || matches.chunk != chunk) {
                this.highlights.remove(key);
                this.blockListByChunk.remove(key);
                this.bedFootByChunk.remove(key);
            } else {
                matches.blocksReady &= ~sections;
                matches.bedsReady &= ~sections;
                removeSections(matches.mutableBlocks(), sections);
                removeSections(matches.beds, sections);
                removeSections(matches.feet, sections);
                publish(this.blockListByChunk, key, matches.blocks);
                publish(this.bedFootByChunk, key, matches.feet);
            }
        }
        if (water != null) {
            if (full || water.chunk != chunk) this.waterByChunk.remove(key);
            else {
                water.ready &= ~sections;
                removeSections(water.sources, sections);
            }
        }
        Set<BlockPos> covered = this.coveredWater.get(world);
        if (covered != null)
            covered.removeIf(pos -> pos.getX() >> 4 == x
                    && pos.getZ() >> 4 == z
                    && (sections & (1 << (pos.getY() >> 4))) != 0
                    && !isWaterSource(world.getBlockState(pos)));
        if (this.anyConsumerActive()) {
            this.scanQueue.add(key);
            for (UpdateListener listener : this.updateListeners) listener.onChunkQueued(x, z);
        }
    }

    public void onChunkUnloaded(World world, int x, int z) {
        if (world != this.world) return;
        long key = key(x, z);
        this.scanQueue.remove(key);
        this.highlights.remove(key);
        this.blockListByChunk.remove(key);
        this.bedFootByChunk.remove(key);
        this.waterByChunk.remove(key);
        this.bedQueries.removeIf(query -> query.intersects(x, z, ALL_SECTIONS));
        for (UpdateListener listener : this.updateListeners) listener.onChunkRemoved(x, z);
    }

    /** Appends both halves in the same X/Y/Z order as the bounded live search. */
    public void collectBedBlocks(World world, BlockPos center, int radius, List<BlockPos> output) {
        this.collectBedBlocks(world, center.add(-radius, -radius, -radius), center.add(radius, radius, radius), output);
    }

    public void collectBedBlocks(World world, BlockPos min, BlockPos max, List<BlockPos> output) {
        this.useWorld(world);
        BedQuery query = new BedQuery(min, max);
        int volume = query.overlap(query);
        if (volume == 0) return;
        BedQuery reuse = null;
        int reusedVolume = 0;
        for (BedQuery previous : this.bedQueries) {
            int overlap = query.overlap(previous);
            if (overlap == volume) {
                for (BlockPos pos : previous.matches) if (query.contains(pos)) output.add(pos);
                return;
            }
            if (overlap > reusedVolume) {
                reuse = previous;
                reusedVolume = overlap;
            }
        }
        if (reuse != null) {
            for (BlockPos pos : reuse.matches) if (query.contains(pos)) query.matches.add(pos);
        }
        boolean debug = world.getGeneratorType() == WorldGeneratorType.DEBUG_ALL_BLOCK_STATES;
        for (int cx = query.minX >> 4; cx <= query.maxX >> 4; cx++) {
            for (int cz = query.minZ >> 4; cz <= query.maxZ >> 4; cz++) {
                WorldChunk chunk = world.getChunkAt(cx, cz);
                if (chunk instanceof EmptyChunk) continue;
                HighlightChunk indexed = this.highlights.get(key(cx, cz));
                int ready = 0;
                if (!debug && indexed != null && indexed.chunk == chunk) {
                    ready = indexed.bedsReady;
                    for (BlockPos pos : indexed.beds) {
                        if (query.contains(pos) && (reuse == null || !reuse.contains(pos))) query.matches.add(pos);
                    }
                }
                query.scanMissing(world, chunk, ready, debug, reuse);
            }
        }
        query.matches.sort(BED_ORDER);
        if (this.bedQueries.size() == BED_QUERY_LIMIT) this.bedQueries.remove(BED_QUERY_LIMIT - 1);
        this.bedQueries.add(0, query);
        output.addAll(query.matches);
    }

    private int scanChunk(WorldChunk chunk, boolean scanHighlights, boolean scanWater, int maxSections) {
        long key = key(chunk.chunkX, chunk.chunkZ);
        HighlightChunk found = scanHighlights ? this.highlights.get(key) : null;
        if (scanHighlights && (found == null || found.chunk != chunk)) {
            found = new HighlightChunk(chunk);
            this.highlights.put(key, found);
            this.blockListByChunk.remove(key);
            this.bedFootByChunk.remove(key);
        }
        int blocks = found != null && this.isBlockListActive() ? ALL_SECTIONS & ~found.blocksReady : 0;
        int beds = found != null && this.bedAttached ? ALL_SECTIONS & ~found.bedsReady : 0;
        if (blocks != 0) this.blockListMatcher.beginScanPass();
        boolean airMatches = blocks != 0 && this.blockListMatcher.matchesBlock(Blocks.AIR.defaultState());
        WaterChunk water = null;
        if (scanWater || this.shouldIndexWater(chunk)) {
            water = this.waterByChunk.get(key);
            if (water == null || water.chunk != chunk) water = new WaterChunk(chunk);
        }
        int sources = water == null ? 0 : ALL_SECTIONS & ~water.ready;
        int walked = 0, processed = 0;
        WorldChunkSection[] sections = chunk.getSections();
        int baseX = chunk.chunkX << 4, baseZ = chunk.chunkZ << 4;
        for (int mask = blocks | beds | sources; mask != 0; mask &= mask - 1) {
            if (walked >= maxSections) break;
            int si = Integer.numberOfTrailingZeros(mask);
            processed |= 1 << si;
            WorldChunkSection section = sections[si];
            boolean findBlocks = (blocks & (1 << si)) != 0;
            if (section == null || section.isEmpty() && !(findBlocks && airMatches)) continue;
            walked++;
            boolean findBeds = (beds & (1 << si)) != 0, findSources = (sources & (1 << si)) != 0;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState state = section.getBlockState(x, y, z);
                        if (state == null || !airMatches && state.getBlock() == Blocks.AIR) continue;
                        boolean block = findBlocks && this.blockListMatcher.matchesBlock(state);
                        boolean bed = findBeds && state.getBlock() instanceof BedBlock;
                        boolean source = findSources && isWaterSource(state);
                        if (!block && !bed && !source) continue;
                        BlockPos pos = new BlockPos(baseX + x, (si << 4) + y, baseZ + z);
                        if (block) found.blocks.add(pos);
                        if (bed) {
                            found.beds.add(pos);
                            if (state.get(BedBlock.PART) == BedBlock.Part.FOOT) found.feet.add(pos);
                        }
                        if (source) water.sources.add(pos);
                    }
                }
            }
        }
        if (blocks != 0) {
            found.blocksReady |= blocks & processed;
            if (found.blocksReady == ALL_SECTIONS && found.blocks.size() >= 1024) {
                found.blocks = new PackedBlocks(baseX, baseZ, found.blocks);
            }
            publish(this.blockListByChunk, key, found.blocks);
        }
        if (beds != 0) {
            found.bedsReady |= beds & processed;
            publish(this.bedFootByChunk, key, found.feet);
        }
        if (sources != 0) {
            water.ready |= sources & processed;
            this.waterByChunk.put(key, water);
            if (this.waterByChunk.size() > WATER_CACHE_SIZE)
                this.waterByChunk.remove(this.waterByChunk.keySet().iterator().next());
        }
        return Math.max(walked, 1);
    }

    private boolean shouldIndexWater(WorldChunk chunk) {
        return this.waterWorld == this.world
                && this.world != null
                && mc.player != null
                && Math.abs(chunk.chunkX - ((int) Math.floor(mc.player.x) >> 4)) <= 2
                && Math.abs(chunk.chunkZ - ((int) Math.floor(mc.player.z) >> 4)) <= 2;
    }

    private static void publish(Map<Long, Set<BlockPos>> layer, long key, Set<BlockPos> matches) {
        if (matches.isEmpty()) layer.remove(key);
        else layer.put(key, matches);
    }

    private static void setMatch(Set<BlockPos> matches, BlockPos pos, boolean match) {
        if (match) {
            if (!matches.contains(pos)) matches.add(new BlockPos(pos));
        } else matches.remove(pos);
    }

    private static void removeSections(Set<BlockPos> matches, int sections) {
        matches.removeIf(pos -> (sections & (1 << (pos.getY() >> 4))) != 0);
    }

    public Iterable<Entry<Long, Set<BlockPos>>> entriesBlockList() {
        return this.blockListByChunk.entrySet();
    }

    /** Render-only iterator. The returned position may be reused on the next step. */
    public static Iterable<BlockPos> renderPositions(Set<BlockPos> blocks) {
        if (!(blocks instanceof PackedBlocks)) return blocks;
        return () -> ((PackedBlocks) blocks).iterator(new BlockPos.Mutable());
    }

    public Iterable<Entry<Long, Set<BlockPos>>> entriesBedFeet() {
        return this.bedFootByChunk.entrySet();
    }

    public int totalBlockList() {
        return count(this.blockListByChunk);
    }

    public int totalBedFeet() {
        return count(this.bedFootByChunk);
    }

    private static int count(Map<Long, Set<BlockPos>> layer) {
        int count = 0;
        for (Set<BlockPos> positions : layer.values()) count += positions.size();
        return count;
    }

    public boolean containsBlockList(BlockPos pos) {
        if (pos == null) return false;
        Set<BlockPos> matches = this.blockListByChunk.get(key(pos.getX() >> 4, pos.getZ() >> 4));
        return matches != null && matches.contains(pos);
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    private static final class HighlightChunk {
        final WorldChunk chunk;
        Set<BlockPos> blocks = ConcurrentHashMap.newKeySet();
        final Set<BlockPos> feet = ConcurrentHashMap.newKeySet();
        final Set<BlockPos> beds = new HashSet<>();
        int blocksReady, bedsReady;

        HighlightChunk(WorldChunk chunk) {
            this.chunk = chunk;
        }

        Set<BlockPos> mutableBlocks() {
            if (this.blocks instanceof PackedBlocks) this.blocks = ((PackedBlocks) this.blocks).expand();
            return this.blocks;
        }

        void clearBeds() {
            this.bedsReady = 0;
            this.beds.clear();
            this.feet.clear();
        }
    }

    // One 16x256x16 chunk. A bit per block for neighbor tests, two bytes per match for draw order.
    private static final class PackedBlocks extends AbstractSet<BlockPos> {
        final int baseX, baseZ;
        final BitSet members = new BitSet(65536);
        final char[] order;

        PackedBlocks(int baseX, int baseZ, Set<BlockPos> blocks) {
            this.baseX = baseX;
            this.baseZ = baseZ;
            this.order = new char[blocks.size()];
            int i = 0;
            for (BlockPos pos : blocks) {
                int index = index(pos);
                members.set(index);
                order[i++] = (char) index;
            }
        }

        private static int index(BlockPos pos) {
            return pos.getY() << 8 | (pos.getZ() & 15) << 4 | pos.getX() & 15;
        }

        private BlockPos unpack(int index, BlockPos.Mutable cursor) {
            int x = baseX + (index & 15), y = index >> 8, z = baseZ + (index >> 4 & 15);
            return cursor == null ? new BlockPos(x, y, z) : cursor.set(x, y, z);
        }

        public int size() {
            return order.length;
        }

        public boolean contains(Object obj) {
            if (!(obj instanceof BlockPos)) return false;
            BlockPos pos = (BlockPos) obj;
            return (pos.getX() & ~15) == baseX
                    && (pos.getZ() & ~15) == baseZ
                    && pos.getY() >= 0
                    && pos.getY() < 256
                    && members.get(index(pos));
        }

        public Iterator<BlockPos> iterator() {
            return iterator(null);
        }

        Iterator<BlockPos> iterator(BlockPos.Mutable cursor) {
            return new Iterator<BlockPos>() {
                int i;

                public boolean hasNext() {
                    return i < order.length;
                }

                public BlockPos next() {
                    if (!hasNext()) throw new NoSuchElementException();
                    return unpack(order[i++], cursor);
                }
            };
        }

        Set<BlockPos> expand() {
            // Recreate scanChunk's Y/Z/X insertion order before applying a live change.
            Set<BlockPos> blocks = ConcurrentHashMap.newKeySet();
            for (int i = members.nextSetBit(0); i >= 0; i = members.nextSetBit(i + 1)) blocks.add(unpack(i, null));
            return blocks;
        }
    }

    private static final class WaterChunk {
        final WorldChunk chunk;
        final Set<BlockPos> sources = new HashSet<>();
        int ready;

        WaterChunk(WorldChunk chunk) {
            this.chunk = chunk;
        }
    }

    private static final class BedQuery {
        final int minX, maxX, minY, maxY, minZ, maxZ;
        final List<BlockPos> matches = new ArrayList<>();

        BedQuery(BlockPos min, BlockPos max) {
            this.minX = min.getX();
            this.maxX = max.getX();
            this.minY = Math.max(0, min.getY());
            this.maxY = Math.min(255, max.getY());
            this.minZ = min.getZ();
            this.maxZ = max.getZ();
        }

        boolean contains(BlockPos pos) {
            return pos.getX() >= minX
                    && pos.getX() <= maxX
                    && pos.getY() >= minY
                    && pos.getY() <= maxY
                    && pos.getZ() >= minZ
                    && pos.getZ() <= maxZ;
        }

        boolean intersects(int cx, int cz, int sections) {
            int x = cx << 4, z = cz << 4;
            return maxX >= x
                    && minX <= x + 15
                    && maxZ >= z
                    && minZ <= z + 15
                    && minY <= maxY
                    && (sections & sectionMask()) != 0;
        }

        void update(BlockPos pos, boolean bed) {
            int i = Collections.binarySearch(this.matches, pos, BED_ORDER);
            if (bed && i < 0) this.matches.add(-i - 1, new BlockPos(pos));
            else if (!bed && i >= 0) this.matches.remove(i);
        }

        int overlap(BedQuery other) {
            return length(this.minX, this.maxX, other.minX, other.maxX)
                    * length(this.minY, this.maxY, other.minY, other.maxY)
                    * length(this.minZ, this.maxZ, other.minZ, other.maxZ);
        }

        private static int length(int min, int max, int otherMin, int otherMax) {
            return Math.max(0, Math.min(max, otherMax) - Math.max(min, otherMin) + 1);
        }

        private int sectionMask() {
            return (ALL_SECTIONS << (minY >> 4)) & (ALL_SECTIONS >>> (15 - (maxY >> 4)));
        }

        void scanMissing(World world, WorldChunk chunk, int ready, boolean debug, BedQuery reuse) {
            int x = chunk.chunkX << 4, z = chunk.chunkZ << 4;
            WorldChunkSection[] sections = chunk.getSections();
            BlockPos.Mutable pos = new BlockPos.Mutable();
            int startZ = Math.max(z, minZ), endZ = Math.min(z + 15, maxZ);
            for (int mask = this.sectionMask() & ~ready; mask != 0; mask &= mask - 1) {
                int si = Integer.numberOfTrailingZeros(mask);
                WorldChunkSection section = sections[si];
                if (!debug && (section == null || section.isEmpty())) continue;
                for (int bx = Math.max(x, minX); bx <= Math.min(x + 15, maxX); bx++) {
                    for (int by = Math.max(si << 4, minY); by <= Math.min((si << 4) + 15, maxY); by++) {
                        boolean shared = reuse != null
                                && bx >= reuse.minX
                                && bx <= reuse.maxX
                                && by >= reuse.minY
                                && by <= reuse.maxY;
                        for (int bz = startZ; bz <= endZ; bz++) {
                            if (shared && bz >= reuse.minZ && bz <= reuse.maxZ) {
                                bz = reuse.maxZ;
                                continue;
                            }
                            BlockState state = debug
                                    ? world.getBlockState(pos.set(bx, by, bz))
                                    : section.getBlockState(bx & 15, by & 15, bz & 15);
                            if (state.getBlock() instanceof BedBlock) this.matches.add(new BlockPos(bx, by, bz));
                        }
                    }
                }
            }
        }
    }

    public interface UpdateListener {
        void onBlockChanged(BlockPos pos, BlockState state);

        void onChunkQueued(int chunkX, int chunkZ);

        void onChunkRemoved(int chunkX, int chunkZ);

        void onCacheCleared();
    }
}
