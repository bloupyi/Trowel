package com.stackmc.trowel.engine;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.api.Keys;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;

import java.util.Map;

/**
 * What an operation wants to place, computed off the main thread.
 *
 * <p>Safeguards act while computing, in this order: a block outside the buildable area never
 * gets in (it is counted, to report it); a block the filter rejects (global mask, protected
 * marker) does not get in either; finally exceeding the limit stops the computation at once.
 * The limit therefore only counts what will really be placed, and an oversized shape does not
 * fill the memory before being refused.</p>
 *
 * <p>Marker settings travel with the blocks: a pasted or moved marker keeps its own. A position
 * placed twice keeps the last value.</p>
 */
public final class ChangeSet {

    /** What an operation may place at a position, current block included. */
    @FunctionalInterface
    public interface Gate {
        boolean accept(int x, int y, int z, BlockData data);
    }

    private final Long2ObjectLinkedOpenHashMap<BlockData> blocks = new Long2ObjectLinkedOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Map<String, String>> params = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet named = new LongOpenHashSet();
    private final Long2ObjectOpenHashMap<BlockState> tiles = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<org.bukkit.block.Biome> biomes = new Long2ObjectOpenHashMap<>();
    private final java.util.List<EntityCopy> entities = new java.util.ArrayList<>();
    private final java.util.List<EntityCopy.Live> removals = new java.util.ArrayList<>();
    private final Box bounds;
    private final int limit;
    private final Gate gate;
    private Progress progress;
    private long outside;
    private long refused;

    /** No bounds, no limit. */
    public ChangeSet() {
        this(null, Integer.MAX_VALUE, null);
    }

    public ChangeSet(Box bounds, int limit) {
        this(bounds, limit, null);
    }

    private BlockView reading;

    /** The world as the operation found it: {@code ^} patterns read the block they change there. */
    public ChangeSet reading(BlockView view) {
        this.reading = view;
        return this;
    }

    /** Publishes progress and stops if the player cancels. */
    public ChangeSet track(Progress progress) {
        this.progress = progress;
        return this;
    }

    /**
     * @param bounds buildable part, or {@code null}
     * @param limit  number of blocks beyond which computing stops
     * @param gate   extra filter, or {@code null}
     */
    public ChangeSet(Box bounds, int limit, Gate gate) {
        this.bounds = bounds;
        this.limit = limit;
        this.gate = gate;
    }

    /** Places this block; {@code null} (a pattern that places nothing here) is ignored. */
    public void set(int x, int y, int z, BlockData data) {
        if (data == null) {
            return;
        }
        if (bounds != null && !bounds.contains(x, y, z)) {
            outside++;
            return;
        }
        if (gate != null && !gate.accept(x, y, z, data)) {
            refused++;
            return;
        }
        org.bukkit.block.Biome biome = com.stackmc.trowel.pattern.BiomePattern.of(data);
        if (biome != null) {
            biomes.put(Keys.pack(x & ~3, y & ~3, z & ~3), biome);
            return;
        }
        com.stackmc.trowel.pattern.KeepStatePattern keep = com.stackmc.trowel.pattern.KeepStatePattern.of(data);
        if (keep != null) {
            BlockData current = blocks.get(Keys.pack(x, y, z));
            if (current == null && reading != null) {
                current = reading.get(x, y, z);
            }
            data = keep.apply(current);
            if (data == null) {
                return;
            }
        }
        long key = Keys.pack(x, y, z);
        if (blocks.size() >= limit && !blocks.containsKey(key)) {
            throw new IllegalArgumentException("Too many blocks: the operation exceeds " + limit
                    + ". Shrink the selection, the radius or the height.");
        }
        blocks.put(key, data);
        params.remove(key);
        tiles.remove(key);
        Map<String, String> carried = NamedMarkers.carried(data);
        if (carried != null) {
            params.put(key, carried);
            named.remove(key);
        } else if (NamedMarkers.is(data)) {
            named.add(key);
        } else {
            named.remove(key);
        }
        if (progress != null && (blocks.size() & 1023) == 0) {
            progress.found(blocks.size());
            progress.check();
        }
    }

    public void set(long key, BlockData data) {
        set(Keys.x(key), Keys.y(key), Keys.z(key), data);
    }

    public BlockData get(long key) {
        return blocks.get(key);
    }

    /** The block placed at this position is a marker, with these settings. No effect if the block was not accepted. */
    public void params(long key, Map<String, String> values) {
        if (!blocks.containsKey(key)) {
            return;
        }
        params.put(key, values);
    }

    /**
     * The block placed at this position gets the data of this one (sign text, chest content...),
     * its block state being the one placed. No effect if the block was not accepted.
     */
    public void tile(long key, BlockState state) {
        if (state != null && blocks.containsKey(key)) {
            tiles.put(key, state);
        }
    }

    /** Puts this entity in the world after the blocks, if it stands in the buildable area. */
    public void entity(EntityCopy entity) {
        if (bounds != null && !bounds.contains((int) Math.floor(entity.x()), (int) Math.floor(entity.y()),
                (int) Math.floor(entity.z()))) {
            outside++;
            return;
        }
        entities.add(entity);
    }

    /** Takes this entity out of the world after the blocks, if it stands in the buildable area. */
    public void remove(EntityCopy.Live entity) {
        EntityCopy at = entity.copy();
        if (bounds != null && !bounds.contains((int) Math.floor(at.x()), (int) Math.floor(at.y()),
                (int) Math.floor(at.z()))) {
            return;
        }
        removals.add(entity);
    }

    /** Biomes to set, keyed by the lowest corner of each 4x4x4 cell. */
    public Long2ObjectOpenHashMap<org.bukkit.block.Biome> biomes() {
        return biomes;
    }

    public java.util.List<EntityCopy> entities() {
        return entities;
    }

    public java.util.List<EntityCopy.Live> removals() {
        return removals;
    }

    public Long2ObjectOpenHashMap<BlockState> tiles() {
        return tiles;
    }

    /** Positions where a marker was asked for by name. */
    public LongOpenHashSet named() {
        return named;
    }

    public Long2ObjectLinkedOpenHashMap<BlockData> blocks() {
        return blocks;
    }

    public Long2ObjectOpenHashMap<Map<String, String>> params() {
        return params;
    }

    /** Blocks dropped because they left the buildable area. */
    public long outside() {
        return outside;
    }

    /** Blocks dropped by the global mask or marker protection. */
    public long refused() {
        return refused;
    }

    public int size() {
        return blocks.size();
    }

    public boolean isEmpty() {
        return blocks.isEmpty() && params.isEmpty() && biomes.isEmpty() && entities.isEmpty() && removals.isEmpty();
    }
}
