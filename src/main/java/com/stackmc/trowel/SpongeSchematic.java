package com.stackmc.trowel;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.api.Keys;
import com.stackmc.trowel.engine.EntityCopy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * WorldEdit's schematics ({@code .schem}, Sponge format versions 1 to 3): read into Trowel's
 * library, written from it (version 3).
 */
public final class SpongeSchematic {

    private static final String AIR = "minecraft:air";

    private SpongeSchematic() {
    }

    /**
     * A read file, positions relative to its origin (where WorldEdit's player stood).
     *
     * @param tiles block NBT, as the world stores it
     */
    public record Imported(Box bounds, List<String> palette, int[] cells, Map<Long, Map<String, Object>> tiles,
                           List<EntityCopy> entities, int dataVersion) {
    }

    /** Whether this NBT root looks like a Sponge schematic. */
    public static boolean is(Map<String, Object> root) {
        Map<String, Object> s = schematic(root);
        return s.containsKey("Width") && (s.containsKey("Blocks") || s.containsKey("BlockData"));
    }

    private static Map<String, Object> schematic(Map<String, Object> root) {
        Map<String, Object> inner = Nbt.compound(root.get("Schematic"));
        return inner != null ? inner : root;
    }

    /** @param maxVolume larger files are refused before their blocks are read */
    public static Imported read(Map<String, Object> root, long maxVolume) throws IOException {
        Map<String, Object> s = schematic(root);
        int version = Nbt.integer(s.get("Version"), 1);
        if (version > 3) {
            throw new IOException("Sponge schematic version " + version + " is not known yet");
        }
        int width = Nbt.integer(s.get("Width"), 0) & 0xFFFF;
        int height = Nbt.integer(s.get("Height"), 0) & 0xFFFF;
        int length = Nbt.integer(s.get("Length"), 0) & 0xFFFF;
        long volume = (long) width * height * length;
        if (volume == 0) {
            throw new IOException("empty schematic");
        }
        if (volume > maxVolume) {
            throw new IOException(width + "x" + height + "x" + length + " is " + volume + " blocks, the maximum is "
                    + maxVolume);
        }
        int dataVersion = Nbt.integer(s.get("DataVersion"), TileNbt.COMPONENTS - 1);
        int[] offset = s.get("Offset") instanceof int[] o && o.length == 3 ? o : new int[3];
        Map<String, Object> metadata = Nbt.compound(s.get("Metadata"));
        // Up to version 2, WorldEdit wrote the world position as Offset and the paste offset in its metadata.
        int[] absolute = new int[3];
        if (version < 3) {
            absolute = offset;
            offset = metadata != null && metadata.containsKey("WEOffsetX")
                    ? new int[]{Nbt.integer(metadata.get("WEOffsetX"), 0), Nbt.integer(metadata.get("WEOffsetY"), 0),
                    Nbt.integer(metadata.get("WEOffsetZ"), 0)}
                    : new int[3];
        }

        Map<String, Object> blocks = version >= 3 ? Nbt.compound(s.get("Blocks")) : s;
        if (blocks == null) {
            throw new IOException("no blocks");
        }
        Map<String, Object> paletteTag = Nbt.compound(blocks.get("Palette"));
        Object data = blocks.get(version >= 3 ? "Data" : "BlockData");
        if (paletteTag == null || !(data instanceof byte[] packed)) {
            throw new IOException("no block palette");
        }
        String[] byIndex = new String[paletteTag.size()];
        for (Map.Entry<String, Object> entry : paletteTag.entrySet()) {
            int index = Nbt.integer(entry.getValue(), -1);
            if (index < 0 || index >= byIndex.length) {
                throw new IOException("damaged block palette");
            }
            byIndex[index] = entry.getKey();
        }
        if (packed.length < volume) {
            throw new IOException("damaged block data");
        }
        // Only the states the blocks use: each one is parsed on the main thread.
        List<String> palette = new ArrayList<>();
        int[] remap = new int[byIndex.length];
        java.util.Arrays.fill(remap, -1);
        Map<String, Integer> seen = new HashMap<>();

        int[] cells = new int[(int) volume * 4];
        int at = 0;
        for (int i = 0; i < volume; i++) {
            int value = 0;
            int shift = 0;
            int b;
            do {
                if (at >= packed.length || shift > 28) {
                    throw new IOException("damaged block data");
                }
                b = packed[at++];
                value |= (b & 0x7F) << shift;
                shift += 7;
            } while ((b & 0x80) != 0);
            if (value < 0 || value >= remap.length) {
                throw new IOException("damaged block data");
            }
            if (remap[value] < 0) {
                remap[value] = seen.computeIfAbsent(byIndex[value] == null ? AIR : byIndex[value], k -> {
                    palette.add(k);
                    return palette.size() - 1;
                });
            }
            int x = i % width;
            int z = (i / width) % length;
            int y = i / (width * length);
            cells[i * 4] = x + offset[0];
            cells[i * 4 + 1] = y + offset[1];
            cells[i * 4 + 2] = z + offset[2];
            cells[i * 4 + 3] = remap[value];
        }

        Map<Long, Map<String, Object>> tiles = new LinkedHashMap<>();
        Object tileList = blocks.containsKey("BlockEntities") ? blocks.get("BlockEntities") : s.get("TileEntities");
        for (Object element : Nbt.list(tileList)) {
            Map<String, Object> tile = Nbt.compound(element);
            if (tile == null || !(tile.get("Pos") instanceof int[] pos) || pos.length != 3
                    || pos[0] < 0 || pos[0] >= width || pos[1] < 0 || pos[1] >= height || pos[2] < 0 || pos[2] >= length) {
                continue;
            }
            Map<String, Object> nbt = new LinkedHashMap<>();
            Map<String, Object> inner = version >= 3 ? Nbt.compound(tile.get("Data")) : tile;
            if (inner != null) {
                nbt.putAll(inner);
            }
            nbt.remove("Pos");
            Object id = tile.get("Id");
            nbt.remove("Id");
            if (id instanceof String type) {
                nbt.put("id", type);
            }
            tiles.put(Keys.pack(pos[0] + offset[0], pos[1] + offset[1], pos[2] + offset[2]), nbt);
        }

        List<EntityCopy> entities = new ArrayList<>();
        for (Object element : Nbt.list(s.get("Entities"))) {
            Map<String, Object> entity = Nbt.compound(element);
            List<Object> pos = entity == null ? List.of() : Nbt.list(entity.get("Pos"));
            if (pos.size() != 3 || !(entity.get("Id") instanceof String id)) {
                continue;
            }
            if (entities.size() >= SchematicLibrary.MAX_ENTITIES) {
                throw new IOException("more than " + SchematicLibrary.MAX_ENTITIES + " entities");
            }
            Map<String, Object> nbt = new LinkedHashMap<>();
            Map<String, Object> inner = version >= 3 ? Nbt.compound(entity.get("Data")) : entity;
            if (inner != null) {
                nbt.putAll(inner);
            }
            nbt.remove("Id");
            nbt.remove("UUID");
            nbt.put("id", id);
            double x = ((Number) pos.get(0)).doubleValue() - absolute[0] + offset[0];
            double y = ((Number) pos.get(1)).doubleValue() - absolute[1] + offset[1];
            double z = ((Number) pos.get(2)).doubleValue() - absolute[2] + offset[2];
            nbt.put("Pos", new ArrayList<>(List.of(x, y, z)));
            nbt.put("DataVersion", dataVersion);
            List<Object> rotation = Nbt.list(nbt.get("Rotation"));
            float yaw = rotation.size() == 2 ? ((Number) rotation.get(0)).floatValue() : 0;
            float pitch = rotation.size() == 2 ? ((Number) rotation.get(1)).floatValue() : 0;
            entities.add(new EntityCopy(x, y, z, yaw, pitch, EntityCopy.IDENTITY, Nbt.writeGzip(nbt)));
        }

        Box bounds = new Box(offset[0], offset[1], offset[2], offset[0] + width - 1, offset[1] + height - 1,
                offset[2] + length - 1);
        return new Imported(bounds, palette, cells, tiles, entities, dataVersion);
    }

    /** Version 3, positions relative to the copy origin through Offset, like WorldEdit writes it. */
    static byte[] write(String name, String author, SchematicLibrary.Raw raw, int dataVersion, long created)
            throws IOException {
        Box b = raw.bounds();
        int width = b.width();
        int height = b.height();
        int length = b.depth();
        List<String> palette = raw.palette();
        Map<String, Integer> ids = new LinkedHashMap<>();
        ids.put(AIR, 0);
        int[] remap = new int[palette.size()];
        for (int i = 0; i < palette.size(); i++) {
            remap[i] = ids.computeIfAbsent(palette.get(i), k -> ids.size());
        }
        long volume = (long) width * height * length;
        if (volume > Integer.MAX_VALUE - 8) {
            throw new IOException("too large for a .schem (" + volume + " blocks in its box), download it as raw");
        }
        int[] grid = new int[(int) volume];
        // Which cells hold a block, for the block entities: a bit each, not a map entry each.
        java.util.BitSet filled = new java.util.BitSet((int) volume);
        int[] c = raw.cells();
        for (int i = 0; i < c.length; i += 4) {
            int x = c[i] - b.minX();
            int y = c[i + 1] - b.minY();
            int z = c[i + 2] - b.minZ();
            int at = x + z * width + y * width * length;
            grid[at] = remap[c[i + 3]];
            filled.set(at);
        }
        List<String> byId = new ArrayList<>(ids.keySet());
        ByteArrayOutputStream varints = new ByteArrayOutputStream(grid.length);
        for (int value : grid) {
            while ((value & ~0x7F) != 0) {
                varints.write((value & 0x7F) | 0x80);
                value >>>= 7;
            }
            varints.write(value);
        }

        Map<String, Object> paletteTag = new LinkedHashMap<>();
        ids.forEach(paletteTag::put);
        List<Object> tiles = new ArrayList<>();
        for (Map.Entry<long[], byte[]> tile : raw.tiles().entrySet()) {
            long[] p = tile.getKey();
            if (!b.contains((int) p[0], (int) p[1], (int) p[2])) {
                continue;
            }
            int at = (int) (p[0] - b.minX()) + (int) (p[2] - b.minZ()) * width + (int) (p[1] - b.minY()) * width * length;
            if (!filled.get(at)) {
                continue;
            }
            String state = byId.get(grid[at]);
            Map<String, Object> nbt = TileNbt.toBlock(tile.getValue(), state);
            String id = (String) nbt.remove("id");
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("Pos", new int[]{(int) p[0] - b.minX(), (int) p[1] - b.minY(), (int) p[2] - b.minZ()});
            entry.put("Id", id);
            entry.put("Data", nbt);
            tiles.add(entry);
        }
        List<Object> entities = new ArrayList<>();
        for (EntityCopy entity : raw.entities()) {
            Map<String, Object> nbt = new LinkedHashMap<>(Nbt.readGzip(entity.data(), TileNbt.BUDGET));
            String id = Nbt.string(nbt.remove("id"), null);
            if (id == null) {
                continue;
            }
            List<Object> pos = new ArrayList<>(List.of(entity.x() - b.minX(), entity.y() - b.minY(),
                    entity.z() - b.minZ()));
            nbt.remove("UUID");
            nbt.remove("DataVersion");
            nbt.put("Pos", pos);
            nbt.put("Rotation", new ArrayList<>(List.of(entity.yaw(), entity.pitch())));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("Pos", pos);
            entry.put("Id", id);
            entry.put("Data", nbt);
            entities.add(entry);
        }

        Map<String, Object> blocks = new LinkedHashMap<>();
        blocks.put("Palette", paletteTag);
        blocks.put("Data", varints.toByteArray());
        blocks.put("BlockEntities", tiles);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("Name", name);
        metadata.put("Author", author);
        metadata.put("Date", created);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("Version", 3);
        s.put("DataVersion", dataVersion);
        s.put("Metadata", metadata);
        s.put("Width", (short) width);
        s.put("Height", (short) height);
        s.put("Length", (short) length);
        s.put("Offset", new int[]{b.minX(), b.minY(), b.minZ()});
        s.put("Blocks", blocks);
        s.put("Entities", entities);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("Schematic", s);
        return Nbt.writeGzip(root);
    }
}
