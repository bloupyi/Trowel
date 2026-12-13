package com.stackmc.trowel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Block data (sign text, chest content...) between Trowel's form and the form of other
 * schematics.
 *
 * <p>Trowel keeps it as the item that carries the block (what Paper gives for a block state):
 * the block's own NBT plus a few item components (content, patterns, head...). WorldEdit and
 * Litematica keep the block's NBT as the world stores it. Both carry the same data.</p>
 */
public final class TileNbt {

    /** The first data version where items have components (1.20.5). */
    static final int COMPONENTS = 3837;
    static final long BUDGET = 64L << 20;

    private TileNbt() {
    }

    /** Block NBT key, item component; {@code Items} and {@code LootTable} are handled apart. */
    private static final String[][] SAME = {
            {"lock", "minecraft:lock"},
            {"patterns", "minecraft:banner_patterns"},
            {"profile", "minecraft:profile"},
            {"note_block_sound", "minecraft:note_block_sound"},
            {"sherds", "minecraft:pot_decorations"},
            {"bees", "minecraft:bees"},
    };

    /** The block entity type of a block, for a file that only says the block. */
    public static String blockEntityId(String state) {
        String id = state.contains("[") ? state.substring(0, state.indexOf('[')) : state;
        String name = id.substring(id.indexOf(':') + 1);
        if (name.endsWith("hanging_sign")) {
            return "minecraft:hanging_sign";
        }
        if (name.endsWith("_sign")) {
            return "minecraft:sign";
        }
        if (name.endsWith("_banner")) {
            return "minecraft:banner";
        }
        if (name.endsWith("_head") || name.endsWith("_skull")) {
            return "minecraft:skull";
        }
        if (name.endsWith("_bed")) {
            return "minecraft:bed";
        }
        if (name.endsWith("shulker_box")) {
            return "minecraft:shulker_box";
        }
        if (name.endsWith("command_block")) {
            return "minecraft:command_block";
        }
        if (name.startsWith("suspicious_")) {
            return "minecraft:brushable_block";
        }
        return switch (name) {
            case "spawner" -> "minecraft:mob_spawner";
            case "moving_piston" -> "minecraft:piston";
            default -> id;
        };
    }

    /**
     * The block's NBT, from the bytes of the item that carries it (Trowel's form), without
     * position. {@code null} if the bytes are not an item.
     */
    public static Map<String, Object> toBlock(byte[] item, String state) throws IOException {
        Map<String, Object> stack = Nbt.readGzip(item, BUDGET);
        Map<String, Object> components = Nbt.compound(stack.get("components"));
        if (components == null) {
            Map<String, Object> tag = Nbt.compound(stack.get("tag"));
            Map<String, Object> old = tag == null ? null : Nbt.compound(tag.get("BlockEntityTag"));
            Map<String, Object> block = old == null ? new LinkedHashMap<>() : new LinkedHashMap<>(old);
            block.putIfAbsent("id", blockEntityId(state));
            return block;
        }
        Map<String, Object> data = Nbt.compound(components.get("minecraft:block_entity_data"));
        Map<String, Object> block = data == null ? new LinkedHashMap<>() : new LinkedHashMap<>(data);
        String id = Nbt.string(block.get("id"), blockEntityId(state));
        block.put("id", id);
        List<Object> content = Nbt.list(components.get("minecraft:container"));
        if (!content.isEmpty()) {
            if (id.equals("minecraft:decorated_pot")) {
                Map<String, Object> first = Nbt.compound(content.getFirst());
                if (first != null && first.get("item") != null) {
                    block.put("item", first.get("item"));
                }
            } else {
                List<Object> items = new ArrayList<>();
                for (Object entry : content) {
                    Map<String, Object> slot = Nbt.compound(entry);
                    Map<String, Object> stackOf = slot == null ? null : Nbt.compound(slot.get("item"));
                    if (stackOf != null) {
                        Map<String, Object> placed = new LinkedHashMap<>(stackOf);
                        placed.put("Slot", (byte) Nbt.integer(slot.get("slot"), 0));
                        items.add(placed);
                    }
                }
                block.put("Items", items);
            }
        }
        Object name = components.get("minecraft:custom_name");
        if (name != null) {
            block.put(id.equals("minecraft:skull") ? "custom_name" : "CustomName", name);
        }
        Map<String, Object> loot = Nbt.compound(components.get("minecraft:container_loot"));
        if (loot != null) {
            block.put("LootTable", Nbt.string(loot.get("loot_table"), ""));
            if (loot.get("seed") instanceof Long seed) {
                block.put("LootTableSeed", seed);
            }
        }
        for (String[] pair : SAME) {
            Object value = components.get(pair[1]);
            if (value != null) {
                block.put(pair[0], value);
            }
        }
        return block;
    }

    /**
     * The bytes of the item that carries this block NBT (Trowel's form), for the given item and
     * data version; Paper upgrades them when reading.
     */
    public static byte[] toItem(Map<String, Object> blockNbt, String itemId, String blockEntityId, int dataVersion)
            throws IOException {
        Map<String, Object> block = new LinkedHashMap<>(blockNbt);
        block.remove("x");
        block.remove("y");
        block.remove("z");
        block.remove("Pos");
        block.remove("keepPacked");
        block.put("id", Nbt.string(block.get("id"), Nbt.string(block.get("Id"), blockEntityId)));
        block.remove("Id");
        Map<String, Object> stack = new LinkedHashMap<>();
        stack.put("id", itemId);
        if (dataVersion < COMPONENTS) {
            stack.put("Count", (byte) 1);
            stack.put("tag", new LinkedHashMap<>(Map.of("BlockEntityTag", block)));
        } else {
            String id = (String) block.get("id");
            Map<String, Object> components = new LinkedHashMap<>();
            Object items = block.remove("Items");
            if (items != null) {
                List<Object> content = new ArrayList<>();
                for (Object entry : Nbt.list(items)) {
                    Map<String, Object> placed = Nbt.compound(entry);
                    if (placed != null) {
                        Map<String, Object> item = new LinkedHashMap<>(placed);
                        int slot = Nbt.integer(item.remove("Slot"), 0);
                        content.add(new LinkedHashMap<>(Map.of("slot", slot, "item", item)));
                    }
                }
                components.put("minecraft:container", content);
            }
            Object potItem = id.equals("minecraft:decorated_pot") ? block.remove("item") : null;
            if (potItem != null) {
                List<Object> content = new ArrayList<>();
                content.add(new LinkedHashMap<>(Map.of("slot", 0, "item", potItem)));
                components.put("minecraft:container", content);
            }
            Object name = block.remove("CustomName");
            if (name == null && id.equals("minecraft:skull")) {
                name = block.remove("custom_name");
            }
            if (name != null) {
                components.put("minecraft:custom_name", name);
            }
            Object loot = block.remove("LootTable");
            Object seed = block.remove("LootTableSeed");
            if (loot instanceof String table) {
                Map<String, Object> value = new LinkedHashMap<>();
                value.put("loot_table", table);
                if (seed instanceof Long s) {
                    value.put("seed", s);
                }
                components.put("minecraft:container_loot", value);
            }
            for (String[] pair : SAME) {
                Object value = block.remove(pair[0]);
                if (value != null) {
                    components.put(pair[1], value);
                }
            }
            if (block.size() > 1) {
                components.put("minecraft:block_entity_data", block);
            }
            stack.put("count", 1);
            stack.put("components", components);
        }
        stack.put("DataVersion", dataVersion);
        return Nbt.writeGzip(stack);
    }
}
