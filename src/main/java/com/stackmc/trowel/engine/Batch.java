package com.stackmc.trowel.engine;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.api.Keys;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import org.bukkit.block.Biome;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;

import java.util.Map;
import java.util.UUID;

/**
 * An undoable operation: the state before and after, blocks and markers (a {@code null}
 * setting: no marker at that position).
 *
 * <p>Undo places the state before, redo the state after: the same batch moves from one stack to
 * the other without being computed again. Brush strokes of the same gesture merge into it.</p>
 */
public final class Batch {

    final UUID world;
    final String stroke;
    final String label;
    final long createdAt;
    int lastTick;
    final Long2ObjectOpenHashMap<BlockData> before = new Long2ObjectOpenHashMap<>();
    final Long2ObjectOpenHashMap<BlockData> after = new Long2ObjectOpenHashMap<>();
    final Long2ObjectOpenHashMap<Map<String, String>> paramsBefore = new Long2ObjectOpenHashMap<>();
    final Long2ObjectOpenHashMap<Map<String, String>> paramsAfter = new Long2ObjectOpenHashMap<>();
    /** Data of the blocks that have some (sign text, chest content...), before and after. */
    final Long2ObjectOpenHashMap<BlockState> tilesBefore = new Long2ObjectOpenHashMap<>();
    final Long2ObjectOpenHashMap<BlockState> tilesAfter = new Long2ObjectOpenHashMap<>();
    /** Entities the operation put in the world (undo removes them) and took out of it (undo brings them back). */
    final java.util.List<EntityCopy.Live> entitiesAdded = new java.util.ArrayList<>();
    final java.util.List<EntityCopy.Live> entitiesRemoved = new java.util.ArrayList<>();
    /** Biomes of the 4x4x4 cells it changed, keyed by the cell's lowest corner, before and after. */
    final Long2ObjectOpenHashMap<Biome> biomesBefore = new Long2ObjectOpenHashMap<>();
    final Long2ObjectOpenHashMap<Biome> biomesAfter = new Long2ObjectOpenHashMap<>();

    Batch(UUID world, String stroke, int tick, String label) {
        this(world, stroke, tick, label, System.currentTimeMillis());
    }

    Batch(UUID world, String stroke, int tick, String label, long createdAt) {
        this.createdAt = createdAt;
        this.world = world;
        this.stroke = stroke;
        this.lastTick = tick;
        this.label = label;
    }

    public String label() {
        return label;
    }

    public long createdAt() {
        return createdAt;
    }

    public UUID world() {
        return world;
    }

    /** A brush stroke: {@code brush:<slot>:<type>}. */
    public String stroke() {
        return stroke;
    }

    /** Where the operation placed blocks, or {@code null}. */
    public Box bounds() {
        if (after.isEmpty() && paramsAfter.isEmpty()) {
            return biomeBounds(biomesAfter.keySet());
        }
        return bounds(after.isEmpty() ? paramsAfter.keySet() : after.keySet());
    }

    boolean isEmpty() {
        return after.isEmpty() && paramsAfter.isEmpty() && biomesAfter.isEmpty() && entitiesAdded.isEmpty()
                && entitiesRemoved.isEmpty();
    }

    /** Adds a following brush stroke: the oldest before state wins, the newest after state too. */
    void absorb(Batch next) {
        // A block's data goes with its state: only the positions this batch had not touched yet take the older data.
        next.tilesBefore.forEach((key, state) -> {
            if (!before.containsKey((long) key)) {
                tilesBefore.put((long) key, state);
            }
        });
        next.before.forEach(before::putIfAbsent);
        after.putAll(next.after);
        for (Long2ObjectMap.Entry<Map<String, String>> entry : next.paramsBefore.long2ObjectEntrySet()) {
            if (!paramsBefore.containsKey(entry.getLongKey())) {
                paramsBefore.put(entry.getLongKey(), entry.getValue());
            }
        }
        paramsAfter.putAll(next.paramsAfter);
        for (long key : next.after.keySet()) {
            tilesAfter.remove(key);
        }
        tilesAfter.putAll(next.tilesAfter);
        next.biomesBefore.forEach(biomesBefore::putIfAbsent);
        biomesAfter.putAll(next.biomesAfter);
        lastTick = next.lastTick;
    }

    public int size() {
        return Math.max(Math.max(after.size(), paramsAfter.size()), biomesAfter.size());
    }

    /** The blocks covered by these biome cells. */
    static Box biomeBounds(it.unimi.dsi.fastutil.longs.LongCollection cells) {
        Box box = bounds(cells);
        return box == null ? null : new Box(box.minX(), box.minY(), box.minZ(), box.maxX() + 3, box.maxY() + 3,
                box.maxZ() + 3);
    }

    static Box bounds(it.unimi.dsi.fastutil.longs.LongCollection keys) {
        if (keys.isEmpty()) {
            return null;
        }
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        LongIterator it = keys.iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            minX = Math.min(minX, Keys.x(key));
            minY = Math.min(minY, Keys.y(key));
            minZ = Math.min(minZ, Keys.z(key));
            maxX = Math.max(maxX, Keys.x(key));
            maxY = Math.max(maxY, Keys.y(key));
            maxZ = Math.max(maxZ, Keys.z(key));
        }
        return new Box(minX, minY, minZ, maxX, maxY, maxZ);
    }
}
