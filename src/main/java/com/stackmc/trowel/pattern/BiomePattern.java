package com.stackmc.trowel.pattern;

import org.bukkit.Material;
import org.bukkit.block.Biome;
import org.bukkit.block.data.BlockData;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * {@code $plains}: changes the biome where it is placed, and leaves the blocks alone.
 *
 * <p>It hands out its own structure void instance; the change set recognizes that very instance
 * and records a biome for the 4x4x4 cell instead of a block.</p>
 */
public final class BiomePattern implements Pattern {

    private static final Map<BlockData, Biome> TOKENS = Collections.synchronizedMap(new IdentityHashMap<>());

    private final BlockData token;

    public BiomePattern(Biome biome) {
        this.token = Material.STRUCTURE_VOID.createBlockData();
        TOKENS.put(token, biome);
    }

    @Override
    public BlockData at(int x, int y, int z) {
        return token;
    }

    /** The biome this block stands for, or {@code null} for a real block. */
    public static Biome of(BlockData data) {
        if (data == null || data.getMaterial() != Material.STRUCTURE_VOID) {
            return null;
        }
        return TOKENS.get(data);
    }
}
