package com.stackmc.trowel;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.api.Keys;
import com.stackmc.trowel.engine.EntityCopy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpongeSchematicTest {

    private static final int DATA_VERSION = 4671;

    private static Map<String, Object> chest() {
        Map<String, Object> stack = new LinkedHashMap<>();
        stack.put("id", "minecraft:diamond");
        stack.put("count", 3);
        stack.put("Slot", (byte) 4);
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("id", "minecraft:chest");
        block.put("Items", new ArrayList<>(List.of(stack)));
        block.put("CustomName", "Loot");
        block.put("x", 7);
        return block;
    }

    private static Map<String, Object> sign() {
        Map<String, Object> front = new LinkedHashMap<>();
        front.put("messages", new ArrayList<>(List.of("\"Hello\"", "\"\"", "\"\"", "\"\"")));
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("id", "minecraft:sign");
        block.put("front_text", front);
        block.put("is_waxed", (byte) 1);
        return block;
    }

    @Test
    @DisplayName("A chest goes to the item form (content as a component) and back to the block form")
    void tileRoundTrip() throws IOException {
        byte[] item = TileNbt.toItem(chest(), "minecraft:chest", "minecraft:chest", DATA_VERSION);
        Map<String, Object> stack = Nbt.readGzip(item, 1 << 20);
        assertEquals("minecraft:chest", stack.get("id"));
        Map<String, Object> components = Nbt.compound(stack.get("components"));
        assertNotNull(components.get("minecraft:container"));
        assertEquals("Loot", components.get("minecraft:custom_name"));
        assertNull(components.get("minecraft:block_entity_data"), "nothing else to keep");

        Map<String, Object> block = TileNbt.toBlock(item, "minecraft:chest[facing=north]");
        assertEquals("minecraft:chest", block.get("id"));
        assertEquals("Loot", block.get("CustomName"));
        Map<String, Object> slot = Nbt.compound(Nbt.list(block.get("Items")).getFirst());
        assertEquals((byte) 4, slot.get("Slot"));
        assertEquals("minecraft:diamond", slot.get("id"));
        assertEquals(3, slot.get("count"));
        assertNull(block.get("x"));
    }

    @Test
    @DisplayName("A sign keeps its text in the block data of the item")
    void signText() throws IOException {
        byte[] item = TileNbt.toItem(sign(), "minecraft:oak_sign", "minecraft:sign", DATA_VERSION);
        Map<String, Object> data = Nbt.compound(Nbt.compound(Nbt.readGzip(item, 1 << 20).get("components"))
                .get("minecraft:block_entity_data"));
        assertEquals("minecraft:sign", data.get("id"));
        assertEquals((byte) 1, data.get("is_waxed"));
        Map<String, Object> back = TileNbt.toBlock(item, "minecraft:oak_wall_sign[facing=east]");
        assertEquals(Nbt.compound(sign().get("front_text")).get("messages"),
                Nbt.compound(back.get("front_text")).get("messages"));
    }

    @Test
    @DisplayName("Before 1.20.5, the item carries the block data whole, for Paper to upgrade")
    void oldItemFormat() throws IOException {
        Map<String, Object> stack = Nbt.readGzip(TileNbt.toItem(chest(), "minecraft:chest", "minecraft:chest", 3465),
                1 << 20);
        assertEquals((byte) 1, stack.get("Count"));
        Map<String, Object> tag = Nbt.compound(Nbt.compound(stack.get("tag")).get("BlockEntityTag"));
        assertEquals("Loot", tag.get("CustomName"));
        assertEquals(3465, stack.get("DataVersion"));
    }

    @Test
    @DisplayName("Block entity types for blocks whose type has another name")
    void blockEntityIds() {
        assertEquals("minecraft:sign", TileNbt.blockEntityId("minecraft:oak_wall_sign[facing=east]"));
        assertEquals("minecraft:hanging_sign", TileNbt.blockEntityId("minecraft:spruce_wall_hanging_sign"));
        assertEquals("minecraft:banner", TileNbt.blockEntityId("minecraft:red_wall_banner"));
        assertEquals("minecraft:skull", TileNbt.blockEntityId("minecraft:player_head[rotation=3]"));
        assertEquals("minecraft:shulker_box", TileNbt.blockEntityId("minecraft:shulker_box"));
        assertEquals("minecraft:mob_spawner", TileNbt.blockEntityId("minecraft:spawner"));
        assertEquals("minecraft:barrel", TileNbt.blockEntityId("minecraft:barrel[facing=up,open=false]"));
    }

    private static SchematicLibrary.Raw house() throws IOException {
        // Origin at the player's feet: the house spans -1..1 x 0..1 x 0..2, with a hole (no cell) at (1, 1, 2).
        Box bounds = new Box(-1, 0, 0, 1, 1, 2);
        List<String> palette = List.of("minecraft:stone", "minecraft:chest[facing=north,type=single,waterlogged=false]",
                "minecraft:air");
        List<Integer> cells = new ArrayList<>();
        for (int x = -1; x <= 1; x++) {
            for (int y = 0; y <= 1; y++) {
                for (int z = 0; z <= 2; z++) {
                    if (x == 1 && y == 1 && z == 2) {
                        continue;
                    }
                    cells.addAll(List.of(x, y, z, y == 0 ? 0 : x == 0 && z == 1 ? 1 : 2));
                }
            }
        }
        Map<long[], byte[]> tiles = new LinkedHashMap<>();
        tiles.put(new long[]{0, 1, 1}, TileNbt.toItem(chest(), "minecraft:chest", "minecraft:chest", DATA_VERSION));
        Map<String, Object> stand = new LinkedHashMap<>();
        stand.put("id", "minecraft:armor_stand");
        stand.put("UUID", new int[]{1, 2, 3, 4});
        stand.put("DataVersion", DATA_VERSION);
        EntityCopy entity = new EntityCopy(0.5, 1, 2.5, 45, 0, EntityCopy.IDENTITY, Nbt.writeGzip(stand));
        return new SchematicLibrary.Raw(bounds, palette, cells.stream().mapToInt(Integer::intValue).toArray(),
                Map.of(), tiles, List.of(entity));
    }

    @Test
    @DisplayName("Exported as .schem then imported: same blocks at the same places around the origin, data and entities")
    void schemRoundTrip() throws IOException {
        SchematicLibrary.Raw raw = house();
        byte[] file = SpongeSchematic.write("house", "bloup", raw, DATA_VERSION, 0);

        Map<String, Object> root = Nbt.readGzip(file, 1 << 20);
        Map<String, Object> s = Nbt.compound(root.get("Schematic"));
        assertEquals(3, s.get("Version"));
        assertEquals((short) 3, s.get("Width"));
        assertArrayEquals(new int[]{-1, 0, 0}, (int[]) s.get("Offset"));
        assertEquals(0, Nbt.compound(Nbt.compound(s.get("Blocks")).get("Palette")).get("minecraft:air"));

        SpongeSchematic.Imported back = assertInstanceOf(SpongeSchematic.Imported.class,
                SchematicLibrary.parse(file, 1000));
        assertEquals(raw.bounds(), back.bounds());
        Map<Long, String> expected = states(raw.cells(), raw.palette());
        expected.put(Keys.pack(1, 1, 2), "minecraft:air");
        assertEquals(expected, states(back.cells(), back.palette()));
        Map<String, Object> chest = back.tiles().get(Keys.pack(0, 1, 1));
        assertEquals("minecraft:chest", chest.get("id"));
        assertEquals("Loot", chest.get("CustomName"));
        assertEquals(1, back.entities().size());
        EntityCopy stand = back.entities().getFirst();
        assertEquals(0.5, stand.x());
        assertEquals(1.0, stand.y());
        assertEquals(2.5, stand.z());
        assertEquals(45f, stand.yaw());
        Map<String, Object> data = Nbt.readGzip(stand.data(), 1 << 20);
        assertEquals("minecraft:armor_stand", data.get("id"));
        assertNull(data.get("UUID"), "a pasted entity gets a new id");
        assertEquals(DATA_VERSION, data.get("DataVersion"));
    }

    private static Map<Long, String> states(int[] cells, List<String> palette) {
        Map<Long, String> out = new HashMap<>();
        for (int i = 0; i < cells.length; i += 4) {
            out.put(Keys.pack(cells[i], cells[i + 1], cells[i + 2]), palette.get(cells[i + 3]));
        }
        return out;
    }

    @Test
    @DisplayName("A version 2 file from WorldEdit: world position in Offset, origin in its metadata")
    void readsWorldEditVersionTwo() throws IOException {
        Map<String, Object> palette = new LinkedHashMap<>();
        palette.put("minecraft:stone", 0);
        palette.put("minecraft:oak_sign[rotation=0,waterlogged=false]", 1);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("WEOffsetX", -2);
        metadata.put("WEOffsetY", 0);
        metadata.put("WEOffsetZ", 1);
        Map<String, Object> tile = new LinkedHashMap<>(sign());
        tile.remove("id");
        tile.put("Id", "minecraft:sign");
        tile.put("Pos", new int[]{1, 0, 0});
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("Id", "minecraft:item_frame");
        entity.put("Pos", new ArrayList<>(List.of(101.5, 64.0, 200.5)));
        entity.put("Rotation", new ArrayList<>(List.of(90f, 0f)));
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("Version", 2);
        s.put("DataVersion", 3700);
        s.put("Metadata", metadata);
        s.put("Width", (short) 2);
        s.put("Height", (short) 1);
        s.put("Length", (short) 1);
        s.put("Offset", new int[]{100, 64, 200});
        s.put("PaletteMax", 2);
        s.put("Palette", palette);
        s.put("BlockData", new byte[]{0, 1});
        s.put("BlockEntities", new ArrayList<>(List.of(tile)));
        s.put("Entities", new ArrayList<>(List.of(entity)));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            Nbt.writeNamed(out, "Schematic", s);
        }

        SpongeSchematic.Imported back = assertInstanceOf(SpongeSchematic.Imported.class,
                SchematicLibrary.parse(bytes.toByteArray(), 1000));
        assertEquals(new Box(-2, 0, 1, -1, 0, 1), back.bounds());
        assertEquals("minecraft:oak_sign[rotation=0,waterlogged=false]", states(back.cells(), back.palette())
                .get(Keys.pack(-1, 0, 1)));
        assertEquals("minecraft:sign", back.tiles().get(Keys.pack(-1, 0, 1)).get("id"));
        EntityCopy frame = back.entities().getFirst();
        assertEquals(-0.5, frame.x());
        assertEquals(0.0, frame.y());
        assertEquals(1.5, frame.z());
        assertEquals(90f, frame.yaw());
        assertEquals(3700, back.dataVersion());
    }

    @Test
    @DisplayName("A schematic larger than the limit is refused before its blocks are read")
    void refusesTooLarge() throws IOException {
        byte[] file = SpongeSchematic.write("house", "bloup", house(), DATA_VERSION, 0);
        IOException e = assertThrows(IOException.class, () -> SchematicLibrary.parse(file, 10));
        assertTrue(e.getMessage().contains("maximum"));
    }

    @Test
    @DisplayName("A Trowel file is recognized by its header")
    void readsTrowelFiles() throws IOException {
        java.io.File file = java.io.File.createTempFile("trowel", ".tsch");
        file.deleteOnExit();
        SchematicLibrary.write(file, new Box(0, 0, 0, 0, 0, 0), List.of("minecraft:stone"), new int[]{0, 0, 0, 0},
                Map.of(), Map.of(), List.of());
        assertInstanceOf(SchematicLibrary.Raw.class,
                SchematicLibrary.parse(java.nio.file.Files.readAllBytes(file.toPath()), 1000));
        assertThrows(IOException.class, () -> SchematicLibrary.parse(new byte[]{1, 2, 3}, 1000));
    }

    /** A Trowel file with these raw fields after the header. */
    private static byte[] tsch(int[] corners, List<String> palette, int count, int[] cells, int entities)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(0x54534348);
            out.writeInt(3);
            for (int value : corners) {
                out.writeInt(value);
            }
            out.writeInt(palette.size());
            for (String state : palette) {
                out.writeUTF(state);
            }
            out.writeInt(count);
            for (int value : cells) {
                out.writeInt(value);
            }
            out.writeInt(0);
            out.writeInt(0);
            out.writeInt(entities);
            for (int i = 0; i < entities; i++) {
                out.write(new byte[8 * 3 + 4 * 2 + 4 * 9]);
                out.writeInt(0);
            }
        }
        return bytes.toByteArray();
    }

    @Test
    @DisplayName("An uploaded Trowel file is checked before anything is allocated or placed")
    void hostileTrowelFiles() throws IOException {
        int[] unit = {0, 0, 0, 1, 1, 1};
        List<String> stone = List.of("minecraft:stone");
        assertInstanceOf(SchematicLibrary.Raw.class,
                SchematicLibrary.parse(tsch(unit, stone, 1, new int[]{1, 1, 1, 0}, 2), 1000));
        // Half a billion cells announced in a few bytes.
        assertThrows(IOException.class, () -> SchematicLibrary.parse(tsch(unit, stone, 500_000_000, new int[0], 0), 1000));
        assertThrows(IOException.class, () -> SchematicLibrary.parse(tsch(unit, stone, -1, new int[0], 0), 1000));
        // A block outside the announced size, or with a state the palette does not have.
        assertThrows(IOException.class, () -> SchematicLibrary.parse(tsch(unit, stone, 1, new int[]{900, 0, 0, 0}, 0), 1000));
        assertThrows(IOException.class, () -> SchematicLibrary.parse(tsch(unit, stone, 1, new int[]{0, 0, 0, 7}, 0), 1000));
        // Corners whose size overflows an int, which made the volume check pass.
        int[] huge = {0, Integer.MIN_VALUE, 0, 0, Integer.MAX_VALUE - 1, 0};
        assertThrows(IOException.class, () -> SchematicLibrary.parse(tsch(huge, stone, 0, new int[0], 0), 1000));
        assertThrows(IOException.class, () -> SchematicLibrary.parse(
                tsch(unit, stone, 0, new int[0], SchematicLibrary.MAX_ENTITIES + 1), 1000));
    }

    private static byte[] schem(Map<String, Object> palette, byte[] data, int width, List<Object> tiles,
                                List<Object> entities) throws IOException {
        Map<String, Object> blocks = new LinkedHashMap<>();
        blocks.put("Palette", palette);
        blocks.put("Data", data);
        blocks.put("BlockEntities", tiles);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("Version", 3);
        s.put("DataVersion", DATA_VERSION);
        s.put("Width", (short) width);
        s.put("Height", (short) 1);
        s.put("Length", (short) 1);
        s.put("Blocks", blocks);
        s.put("Entities", entities);
        return Nbt.writeGzip(new LinkedHashMap<>(Map.of("Schematic", s)));
    }

    @Test
    @DisplayName("An uploaded .schem keeps only the states its blocks use, and is checked before allocating")
    void hostileSchemFiles() throws IOException {
        Map<String, Object> palette = new LinkedHashMap<>();
        for (int i = 0; i < 5000; i++) {
            palette.put("minecraft:stone_" + i, i);
        }
        SpongeSchematic.Imported back = assertInstanceOf(SpongeSchematic.Imported.class,
                SchematicLibrary.parse(schem(palette, new byte[]{3, 3}, 2, new ArrayList<>(), new ArrayList<>()), 1000));
        assertEquals(List.of("minecraft:stone_3"), back.palette());
        // 60000 blocks announced, 2 given.
        assertThrows(IOException.class, () -> SchematicLibrary.parse(
                schem(palette, new byte[]{3, 3}, 60000, new ArrayList<>(), new ArrayList<>()), 100000));
        Map<String, Object> outside = new LinkedHashMap<>();
        outside.put("Pos", new int[]{5000, 0, 0});
        outside.put("Id", "minecraft:chest");
        back = assertInstanceOf(SpongeSchematic.Imported.class, SchematicLibrary.parse(
                schem(palette, new byte[]{3, 3}, 2, new ArrayList<>(List.of(outside)), new ArrayList<>()), 1000));
        assertTrue(back.tiles().isEmpty());
        List<Object> entities = new ArrayList<>();
        for (int i = 0; i <= SchematicLibrary.MAX_ENTITIES; i++) {
            Map<String, Object> entity = new LinkedHashMap<>();
            entity.put("Id", "minecraft:armor_stand");
            entity.put("Pos", new ArrayList<>(List.of(0.5, 0.0, 0.5)));
            entities.add(entity);
        }
        assertThrows(IOException.class, () -> SchematicLibrary.parse(
                schem(palette, new byte[]{3, 3}, 2, new ArrayList<>(), entities), 1000));
    }

    @Test
    @DisplayName("A hostile file announcing a huge array is refused without allocating it")
    void nbtBudget() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(7);
            out.writeUTF("x");
            out.writeInt(Integer.MAX_VALUE);
        }
        assertThrows(IOException.class, () -> Nbt.readGzip(bytes.toByteArray(), 1 << 20));
    }

    @Test
    @DisplayName("The Litematica file carries block data and entities, positions from the region corner")
    void litematicTiles() throws IOException {
        Map<String, Object> root = Nbt.readGzip(LitematicFile.write("house", "bloup", house(), DATA_VERSION, 0),
                1 << 20);
        Map<String, Object> region = Nbt.compound(Nbt.compound(root.get("Regions")).get("house"));
        Map<String, Object> chest = Nbt.compound(Nbt.list(region.get("TileEntities")).getFirst());
        assertEquals(1, chest.get("x"));
        assertEquals(1, chest.get("y"));
        assertEquals(1, chest.get("z"));
        assertEquals("minecraft:chest", chest.get("id"));
        Map<String, Object> stand = Nbt.compound(Nbt.list(region.get("Entities")).getFirst());
        assertEquals(List.of(1.5, 1.0, 2.5), stand.get("Pos"));
    }
}
