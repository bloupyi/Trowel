package com.stackmc.trowel.pattern;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code ^dark_oak_stairs}: changes the type of the block there and keeps its state (facing, half,
 * waterlogged...) where the new type has it. {@code ^[waterlogged=false]}: keeps the type, changes
 * these properties. {@code ^oak_stairs[half=top]}: both.
 *
 * <p>The block there is only known when placing: this pattern hands out its own token, and the
 * change set turns it into the real block with {@link #apply}. Air stays air.</p>
 */
public final class KeepStatePattern implements Pattern {

    private static final Map<BlockData, KeepStatePattern> TOKENS = Collections.synchronizedMap(new IdentityHashMap<>());
    /** Every state of a block type, by its sorted properties. */
    private static final Map<Material, Map<String, BlockData>> STATES = new ConcurrentHashMap<>();

    private final Material type;
    private final Map<String, String> forced;
    private final BlockData token;
    private final Map<String, BlockData> cache = new ConcurrentHashMap<>();

    private KeepStatePattern(Material type, Map<String, String> forced) {
        this.type = type;
        this.forced = forced;
        this.token = Material.STRUCTURE_VOID.createBlockData();
        TOKENS.put(token, this);
        if (type != null) {
            states(type);
        }
    }

    /** {@code dark_oak_stairs[half=top]}, {@code [waterlogged=false]}: the text after the {@code ^}. */
    public static KeepStatePattern parse(String text) {
        String lower = text.trim().toLowerCase(Locale.ROOT);
        int bracket = lower.indexOf('[');
        String name = bracket < 0 ? lower : lower.substring(0, bracket);
        Map<String, String> forced = bracket < 0 ? Map.of() : properties(lower.substring(bracket));
        Material type = null;
        if (!name.isEmpty()) {
            type = Material.matchMaterial(name);
            if (type == null || !type.isBlock()) {
                throw new IllegalArgumentException("Unknown block: " + name + "." + com.stackmc.trowel.Suggest.block(name));
            }
            Map<String, BlockData> states = states(type);
            String sample = states.keySet().iterator().next();
            for (String key : forced.keySet()) {
                if (!sample.contains(key + "=")) {
                    throw new IllegalArgumentException(name + " has no property " + key + ".");
                }
            }
        } else if (forced.isEmpty()) {
            throw new IllegalArgumentException("Write ^<block>, ^[property=value] or ^<block>[property=value].");
        }
        return new KeepStatePattern(type, forced);
    }

    @Override
    public BlockData at(int x, int y, int z) {
        return token;
    }

    /** The pattern behind a token, or {@code null} for a real block. */
    public static KeepStatePattern of(BlockData data) {
        if (data == null || data.getMaterial() != Material.STRUCTURE_VOID) {
            return null;
        }
        return TOKENS.get(data);
    }

    /** What to place over {@code current}, or {@code null} to leave it. */
    public BlockData apply(BlockData current) {
        if (current == null || current.getMaterial().isAir()) {
            return null;
        }
        String text = current.getAsString(false);
        BlockData known = cache.get(text);
        if (known != null) {
            return known;
        }
        Material target = type == null ? current.getMaterial() : type;
        Map<String, BlockData> states = states(target);
        int bracket = text.indexOf('[');
        Map<String, String> wanted = new TreeMap<>(properties("[" + defaults(target) + "]"));
        if (bracket >= 0) {
            properties(text.substring(bracket)).forEach((key, value) -> {
                if (wanted.containsKey(key)) {
                    wanted.put(key, value);
                }
            });
        }
        forced.forEach((key, value) -> {
            if (wanted.containsKey(key)) {
                wanted.put(key, value);
            }
        });
        BlockData out = states.get(key(wanted));
        if (out == null) {
            Map<String, String> fallback = new TreeMap<>(wanted);
            properties("[" + defaults(target) + "]").forEach((key, value) -> {
                if (!forced.containsKey(key)) {
                    fallback.put(key, value);
                }
            });
            out = states.get(key(fallback));
        }
        if (out == null) {
            out = target.createBlockData();
        }
        if (out.equals(current)) {
            return null;
        }
        cache.put(text, out);
        return out;
    }

    private static Map<String, BlockData> states(Material type) {
        return STATES.computeIfAbsent(type, material -> {
            Map<String, BlockData> out = new LinkedHashMap<>();
            for (BlockData state : material.asBlockType().createBlockDataStates()) {
                String text = state.getAsString(false);
                int bracket = text.indexOf('[');
                out.put(key(bracket < 0 ? Map.of() : properties(text.substring(bracket))), state);
            }
            if (out.isEmpty()) {
                out.put("", material.createBlockData());
            }
            return out;
        });
    }

    private static final Map<Material, String> DEFAULTS = new ConcurrentHashMap<>();

    private static String defaults(Material type) {
        return DEFAULTS.computeIfAbsent(type, material -> {
            String text = material.createBlockData().getAsString(false);
            int bracket = text.indexOf('[');
            return bracket < 0 ? "" : text.substring(bracket + 1, text.length() - 1);
        });
    }

    static String key(Map<String, String> properties) {
        return new TreeMap<>(properties).toString();
    }

    /** {@code [a=1,b=2]} as a map. */
    static Map<String, String> properties(String bracketed) {
        Map<String, String> out = new LinkedHashMap<>();
        String body = bracketed.trim();
        if (body.startsWith("[")) {
            body = body.substring(1);
        }
        if (body.endsWith("]")) {
            body = body.substring(0, body.length() - 1);
        }
        if (body.isBlank()) {
            return out;
        }
        for (String pair : body.split(",")) {
            int equals = pair.indexOf('=');
            if (equals <= 0) {
                throw new IllegalArgumentException("Property expected as name=value, not '" + pair + "'.");
            }
            out.put(pair.substring(0, equals).trim(), pair.substring(equals + 1).trim());
        }
        return out;
    }
}
