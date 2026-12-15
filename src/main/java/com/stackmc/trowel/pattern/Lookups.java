package com.stackmc.trowel.pattern;

import com.stackmc.trowel.Suggest;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.block.Biome;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Block tags ({@code #logs}) and biomes ({@code $plains}) by name. Main thread. */
public final class Lookups {

    private Lookups() {
    }

    /** The blocks of a vanilla (or datapack) block tag, or {@code null} if there is no such tag. */
    public static Set<Material> tag(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        NamespacedKey key = NamespacedKey.fromString(lower);
        if (key == null) {
            return null;
        }
        Tag<Material> tag = Bukkit.getTag(Tag.REGISTRY_BLOCKS, key, Material.class);
        if (tag == null || tag.getValues().isEmpty()) {
            return null;
        }
        Set<Material> out = EnumSet.noneOf(Material.class);
        for (Material material : tag.getValues()) {
            if (material.isBlock()) {
                out.add(material);
            }
        }
        return out;
    }

    /** Block tag names, without the minecraft: prefix. */
    public static List<String> tagNames() {
        List<String> out = new ArrayList<>();
        for (Tag<Material> tag : Bukkit.getTags(Tag.REGISTRY_BLOCKS, Material.class)) {
            NamespacedKey key = tag.getKey();
            out.add(key.getNamespace().equals(NamespacedKey.MINECRAFT) ? key.getKey() : key.asString());
        }
        out.sort(null);
        return out;
    }

    public static Biome biome(String name) {
        NamespacedKey key = NamespacedKey.fromString(name.toLowerCase(Locale.ROOT));
        Biome biome = key == null ? null : RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME).get(key);
        if (biome == null) {
            throw new IllegalArgumentException("Unknown biome: " + name + "." + Suggest.hint(name, biomeNames()));
        }
        return biome;
    }

    /** Biome names, without the minecraft: prefix; those of datapacks keep theirs. */
    public static List<String> biomeNames() {
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME).keyStream()
                .map(key -> key.getNamespace().equals(NamespacedKey.MINECRAFT) ? key.getKey() : key.asString())
                .sorted().toList();
    }
}
