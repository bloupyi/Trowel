package com.stackmc.trowel.engine;

import com.stackmc.trowel.api.Keys;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import org.bukkit.block.data.BlockData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreesTest {

    private static BlockData block() {
        return (BlockData) Proxy.newProxyInstance(BlockData.class.getClassLoader(), new Class<?>[]{BlockData.class},
                (proxy, method, args) -> method.getName().equals("equals") ? proxy == args[0]
                        : method.getName().equals("hashCode") ? System.identityHashCode(proxy) : null);
    }

    private static final BlockData LOG_X = block();
    private static final BlockData LOG_Y = block();
    private static final BlockData LOG_Z = block();
    private static final BlockData LEAVES = block();

    private static Trees.Materials materials(Trees.Species species) {
        return new Trees.Materials(new BlockData[]{LOG_X, LOG_Y, LOG_Z},
                species == Trees.Species.DEAD ? null : LEAVES);
    }

    @Test
    @DisplayName("Every species grows a trunk from its foot, with leaves except the dead tree, within its size")
    void everySpeciesGrows() {
        for (Trees.Species species : Trees.Species.values()) {
            int height = species.size();
            Long2ObjectLinkedOpenHashMap<BlockData> tree = Trees.grow(species, materials(species), height, 7, 0, 64, 0);
            long logs = tree.values().stream().filter(b -> b != LEAVES).count();
            long leaves = tree.values().stream().filter(b -> b == LEAVES).count();
            assertTrue(logs >= height / 2, species + ": " + logs + " logs");
            assertEquals(species == Trees.Species.DEAD, leaves == 0, species + ": " + leaves + " leaves");
            assertTrue(tree.get(Keys.pack(0, 64, 0)) == LOG_Y || species == Trees.Species.MANGROVE,
                    species + ": no upright log at the foot");
            int top = tree.keySet().longStream().mapToInt(Keys::y).max().orElseThrow();
            int spread = tree.keySet().longStream().mapToInt(k -> Math.max(Math.abs(Keys.x(k)), Math.abs(Keys.z(k))))
                    .max().orElseThrow();
            assertTrue(top <= 64 + height * 2, species + " too tall: " + (top - 64));
            assertTrue(spread <= height, species + " too wide: " + spread);
        }
    }

    @Test
    @DisplayName("The same seed gives the same tree, another seed another one")
    void seedIsStable() {
        Trees.Materials m = materials(Trees.Species.OAK);
        Long2ObjectLinkedOpenHashMap<BlockData> a = Trees.grow(Trees.Species.OAK, m, 14, 42, 0, 0, 0);
        Long2ObjectLinkedOpenHashMap<BlockData> b = Trees.grow(Trees.Species.OAK, m, 14, 42, 0, 0, 0);
        Long2ObjectLinkedOpenHashMap<BlockData> c = Trees.grow(Trees.Species.OAK, m, 14, 43, 0, 0, 0);
        assertEquals(a, b);
        assertTrue(!a.equals(c));
    }

    @Test
    @DisplayName("Species are found by name")
    void speciesByName() {
        assertEquals(Trees.Species.DARK_OAK, Trees.Species.parse("dark_oak"));
        assertEquals(null, Trees.Species.parse("baobab"));
    }
}
