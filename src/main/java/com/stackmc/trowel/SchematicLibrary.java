package com.stackmc.trowel;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.engine.Clipboard;
import com.stackmc.trowel.engine.EntityCopy;
import com.stackmc.trowel.api.Keys;
import com.stackmc.trowel.pattern.Colors;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The schematic library: clipboards saved under a name, shared between players (except the
 * ones kept private), markers and settings included.
 *
 * <p>Each schematic has its thumbnail: a colored top view, computed when saving, shown in chat
 * and in windows. Files are read and written off the main thread.</p>
 */
public final class SchematicLibrary {

    private static final int MAGIC = 0x54534348;
    private static final int VERSION = 3;
    private static final int THUMBNAIL = 16;

    /** What the index remembers about a schematic. */
    public record Entry(String name, UUID author, String authorName, long createdAt, int width, int height, int depth,
                        int blocks, boolean shared, String thumbnail) {

        public boolean visibleTo(UUID viewer) {
            return shared || author.equals(viewer);
        }

        public String size() {
            return width + "x" + height + "x" + depth;
        }
    }

    /** A file that was read, waiting for its blocks to be rebuilt on the main thread. */
    record Raw(Box bounds, List<String> palette, int[] cells, Map<long[], Map<String, String>> params,
               Map<long[], byte[]> tiles, List<EntityCopy> entities) {
    }

    /** The file formats a schematic can be downloaded in. */
    public enum Format {
        /** WorldEdit, FAWE, Axiom... (Sponge version 3). */
        SCHEM(".schem"),
        LITEMATIC(".litematic"),
        /** Trowel's own: markers and their settings included. */
        RAW(".tsch");

        public final String extension;

        Format(String extension) {
            this.extension = extension;
        }
    }

    private final JavaPlugin plugin;
    private final File folder;
    private final File indexFile;
    private final Map<String, Entry> index = new TreeMap<>();

    public SchematicLibrary(JavaPlugin plugin) {
        this.plugin = plugin;
        this.folder = new File(plugin.getDataFolder(), "schematics");
        this.indexFile = new File(folder, "library.yml");
        loadIndex();
    }

    public static boolean validName(String name) {
        return name != null && name.matches("[a-z0-9_-]{1,32}");
    }

    public Entry find(String name) {
        return name == null ? null : index.get(name.toLowerCase(Locale.ROOT));
    }

    /** What this player can see, most recent first, filtered by name or author. */
    public List<Entry> list(UUID viewer, String query) {
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT);
        List<Entry> out = new ArrayList<>();
        for (Entry entry : index.values()) {
            if (entry.visibleTo(viewer) && (q.isEmpty() || entry.name().contains(q)
                    || entry.authorName().toLowerCase(Locale.ROOT).contains(q))) {
                out.add(entry);
            }
        }
        out.sort((a, b) -> Long.compare(b.createdAt(), a.createdAt()));
        return out;
    }

    // ------------------------------------------------------------------- index

    private void loadIndex() {
        index.clear();
        if (!indexFile.isFile()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(indexFile);
        for (String name : yaml.getKeys(false)) {
            ConfigurationSection s = yaml.getConfigurationSection(name);
            if (s == null) {
                continue;
            }
            try {
                index.put(name, new Entry(name, UUID.fromString(s.getString("author", "")),
                        s.getString("author-name", "?"), s.getLong("created"), s.getInt("width"), s.getInt("height"),
                        s.getInt("depth"), s.getInt("blocks"), s.getBoolean("shared", true), s.getString("thumbnail", "")));
            } catch (IllegalArgumentException ignored) {
                // A damaged entry is skipped: the rest of the library stays readable.
            }
        }
    }

    private void saveIndex() {
        YamlConfiguration yaml = new YamlConfiguration();
        index.forEach((name, e) -> {
            ConfigurationSection s = yaml.createSection(name);
            s.set("author", e.author().toString());
            s.set("author-name", e.authorName());
            s.set("created", e.createdAt());
            s.set("width", e.width());
            s.set("height", e.height());
            s.set("depth", e.depth());
            s.set("blocks", e.blocks());
            s.set("shared", e.shared());
            s.set("thumbnail", e.thumbnail());
        });
        try {
            folder.mkdirs();
            yaml.save(indexFile);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not save the library index", e);
        }
    }

    // ------------------------------------------------------------------- writing

    /**
     * Saves this clipboard. A taken name can only be overwritten by its author.
     *
     * @param done called on the main thread: {@code null} if all is well, otherwise the reason
     */
    public void save(UUID author, String authorName, boolean admin, String name, Clipboard clipboard, boolean shared,
                     Consumer<String> done) {
        String key = name.toLowerCase(Locale.ROOT);
        Entry existing = index.get(key);
        if (existing != null && !existing.author().equals(author) && !admin) {
            done.accept("'" + key + "' is already taken by " + existing.authorName() + ".");
            return;
        }
        // Block data goes through an item, which can only be built on the main thread.
        Map<Long, byte[]> tiles = new HashMap<>();
        for (Long2ObjectMap.Entry<BlockState> tile : clipboard.tiles().long2ObjectEntrySet()) {
            byte[] bytes = encode(tile.getValue());
            if (bytes != null) {
                tiles.put(tile.getLongKey(), bytes);
            }
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                store(key, author, authorName, shared, clipboard, tiles, done);
            } catch (Throwable e) {
                plugin.getLogger().log(Level.WARNING, "Could not save schematic " + key, e);
                String reason = reason(e, "could not write");
                Bukkit.getScheduler().runTask(plugin, () -> done.accept(reason));
            }
        });
    }

    /** The writing part of {@link #save}, off the main thread. */
    private void store(String key, UUID author, String authorName, boolean shared, Clipboard clipboard,
                       Map<Long, byte[]> tiles, Consumer<String> done) {
        Box b = clipboard.bounds();
        // By block data, not by its text: building a string for each of millions of blocks is slow.
        Map<BlockData, Integer> ids = new HashMap<>();
        List<String> palette = new ArrayList<>();
        Long2ObjectMap<BlockData> cells = clipboard.cells();
        int[] packed = new int[cells.size() * 4];
        int i = 0;
        int solid = 0;
        for (Long2ObjectMap.Entry<BlockData> cell : cells.long2ObjectEntrySet()) {
            long k = cell.getLongKey();
            Integer id = ids.get(cell.getValue());
            if (id == null) {
                id = palette.size();
                ids.put(cell.getValue(), id);
                palette.add(cell.getValue().getAsString());
            }
            packed[i++] = Keys.x(k);
            packed[i++] = Keys.y(k);
            packed[i++] = Keys.z(k);
            packed[i++] = id;
            if (!cell.getValue().getMaterial().isAir()) {
                solid++;
            }
        }
        Entry entry = new Entry(key, author, authorName, System.currentTimeMillis(), b.width(), b.height(),
                b.depth(), solid, shared, thumbnail(clipboard));
        String error = null;
        try {
            write(new File(folder, key + ".tsch"), b, palette, packed,
                    new HashMap<>(clipboard.params()), tiles, clipboard.entities());
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not save schematic " + key, e);
            error = "could not write (" + e.getMessage() + ").";
        }
        String result = error;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (result == null) {
                index.put(key, entry);
                saveIndex();
            }
            done.accept(result);
        });
    }

    /** Why reading or writing a schematic failed, for the player. */
    private String reason(Throwable e, String what) {
        if (e instanceof OutOfMemoryError) {
            plugin.getLogger().warning("Not enough memory for a schematic: raise the server's -Xmx, or use smaller ones.");
            return "not enough memory on the server for a schematic this large (raise -Xmx, or split it).";
        }
        if (!(e instanceof IOException)) {
            plugin.getLogger().log(Level.WARNING, "Schematic: " + what, e);
        }
        return what + " (" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()) + ").";
    }

    /** A block's own data (sign text, chest content...) as the bytes of an item carrying it, or {@code null}. */
    public static byte[] encode(BlockState state) {
        try {
            Material item = state.getBlockData().getPlacementMaterial();
            if (item == null || !item.isItem() || item.isAir()) {
                return null;
            }
            ItemStack stack = ItemStack.of(item);
            if (!stack.editMeta(BlockStateMeta.class, meta -> meta.setBlockState(state))) {
                return null;
            }
            return stack.serializeAsBytes();
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static BlockState decode(byte[] bytes) {
        try {
            return ItemStack.deserializeBytes(bytes).getItemMeta() instanceof BlockStateMeta meta && meta.hasBlockState()
                    ? meta.getBlockState() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Writes next to the file, then swaps: a crash while writing never damages the schematic already there. */
    static void write(File file, Box b, List<String> states, int[] cells, Map<Long, Map<String, String>> params,
                      Map<Long, byte[]> tiles, List<EntityCopy> entities) throws IOException {
        file.getParentFile().mkdirs();
        File temporary = new File(file.getParentFile(), file.getName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                new GZIPOutputStream(new FileOutputStream(temporary))))) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(b.minX());
            out.writeInt(b.minY());
            out.writeInt(b.minZ());
            out.writeInt(b.maxX());
            out.writeInt(b.maxY());
            out.writeInt(b.maxZ());
            out.writeInt(states.size());
            for (String state : states) {
                out.writeUTF(state);
            }
            out.writeInt(cells.length / 4);
            for (int value : cells) {
                out.writeInt(value);
            }
            out.writeInt(params.size());
            for (Map.Entry<Long, Map<String, String>> p : params.entrySet()) {
                out.writeInt(Keys.x(p.getKey()));
                out.writeInt(Keys.y(p.getKey()));
                out.writeInt(Keys.z(p.getKey()));
                out.writeInt(p.getValue().size());
                for (Map.Entry<String, String> v : p.getValue().entrySet()) {
                    out.writeUTF(v.getKey());
                    out.writeUTF(v.getValue());
                }
            }
            out.writeInt(tiles.size());
            for (Map.Entry<Long, byte[]> t : tiles.entrySet()) {
                out.writeInt(Keys.x(t.getKey()));
                out.writeInt(Keys.y(t.getKey()));
                out.writeInt(Keys.z(t.getKey()));
                out.writeInt(t.getValue().length);
                out.write(t.getValue());
            }
            out.writeInt(entities.size());
            for (EntityCopy e : entities) {
                out.writeDouble(e.x());
                out.writeDouble(e.y());
                out.writeDouble(e.z());
                out.writeFloat(e.yaw());
                out.writeFloat(e.pitch());
                for (int value : e.turn()) {
                    out.writeInt(value);
                }
                out.writeInt(e.data().length);
                out.write(e.data());
            }
        }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    // ------------------------------------------------------------------- reading

    /** Loads a schematic; {@code done} gets the clipboard, or {@code failed} the reason. */
    public void load(String name, Consumer<Clipboard> done, Consumer<String> failed) {
        String key = name.toLowerCase(Locale.ROOT);
        File file = new File(folder, key + ".tsch");
        if (!index.containsKey(key) || !file.isFile()) {
            failed.accept("Unknown schematic: " + key + ". //schem list for the library.");
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Raw raw;
            try {
                raw = read(file);
            } catch (Throwable e) {
                String reason = reason(e, "could not read");
                Bukkit.getScheduler().runTask(plugin, () -> failed.accept(reason));
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                Built built;
                try {
                    built = build(raw);
                } catch (Throwable e) {
                    failed.accept(reason(e, "could not read"));
                    return;
                }
                if (built.unknown() > 0) {
                    failed.accept(built.unknown() + " block(s) of this schematic do not exist in this version: "
                            + "replaced by air.");
                }
                done.accept(built.clipboard());
            });
        });
    }

    /**
     * The schematic as a file: Trowel's own ({@code raw}) or a Litematica one. {@code done} and
     * {@code failed} run on the main thread.
     */
    public void export(String name, Format format, int dataVersion, Consumer<byte[]> done, Consumer<String> failed) {
        String key = name.toLowerCase(Locale.ROOT);
        Entry entry = index.get(key);
        File file = new File(folder, key + ".tsch");
        if (entry == null || !file.isFile()) {
            failed.accept("Unknown schematic: " + key + ". //schem list for the library.");
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                byte[] bytes = switch (format) {
                    case RAW -> Files.readAllBytes(file.toPath());
                    case LITEMATIC -> LitematicFile.write(key, entry.authorName(), read(file), dataVersion,
                            entry.createdAt());
                    case SCHEM -> SpongeSchematic.write(key, entry.authorName(), read(file), dataVersion,
                            entry.createdAt());
                };
                Bukkit.getScheduler().runTask(plugin, () -> done.accept(bytes));
            } catch (Throwable e) {
                // Whatever happens, failed runs: it frees the player's "download being prepared".
                String reason = reason(e, "could not convert");
                Bukkit.getScheduler().runTask(plugin, () -> failed.accept(reason));
            }
        });
    }

    static Raw read(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            return read(in, Long.MAX_VALUE);
        }
    }

    /** At most this many entities in a file brought from elsewhere: each is spawned in one tick when pasted. */
    static final int MAX_ENTITIES = 4096;

    /**
     * @param maxVolume a file brought from elsewhere: larger ones are refused, and every count and
     *                  position is checked before anything is allocated; {@link Long#MAX_VALUE} for the library
     */
    static Raw read(java.io.InputStream stream, long maxVolume) throws IOException {
        boolean checked = maxVolume != Long.MAX_VALUE;
        long[] left = {checked ? maxVolume * 16 + (64L << 20) : Long.MAX_VALUE};
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream)))) {
            if (in.readInt() != MAGIC) {
                throw new IOException("unknown format");
            }
            int version = in.readInt();
            if (version > VERSION) {
                throw new IOException("made by a newer Trowel");
            }
            int[] corners = {in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt()};
            long volume = 1;
            for (int axis = 0; axis < 3; axis++) {
                volume *= Math.abs((long) corners[axis + 3] - corners[axis]) + 1;
                if (checked && volume > maxVolume) {
                    throw new IOException("larger than the maximum, " + maxVolume + " blocks");
                }
            }
            Box bounds = new Box(corners[0], corners[1], corners[2], corners[3], corners[4], corners[5]);
            int states = count(in.readInt(), checked ? volume : Integer.MAX_VALUE, 16, left);
            List<String> palette = new ArrayList<>(states);
            for (int i = 0; i < states; i++) {
                String state = in.readUTF();
                spend(left, 2L * state.length());
                palette.add(state);
            }
            int count = count(in.readInt(), checked ? volume : Integer.MAX_VALUE / 4, 16, left);
            int[] cells = new int[count * 4];
            for (int i = 0; i < cells.length; i++) {
                cells[i] = in.readInt();
                if (checked && i % 4 == 3 && (cells[i] < 0 || cells[i] >= states
                        || !bounds.contains(cells[i - 3], cells[i - 2], cells[i - 1]))) {
                    throw new IOException("damaged block data");
                }
            }
            int paramCount = count(in.readInt(), checked ? count : Integer.MAX_VALUE, 64, left);
            Map<long[], Map<String, String>> params = new LinkedHashMap<>();
            for (int i = 0; i < paramCount; i++) {
                long[] at = {in.readInt(), in.readInt(), in.readInt()};
                int n = count(in.readInt(), Integer.MAX_VALUE, 64, left);
                Map<String, String> values = new LinkedHashMap<>();
                for (int j = 0; j < n; j++) {
                    String key = in.readUTF();
                    String value = in.readUTF();
                    spend(left, 2L * (key.length() + value.length()));
                    values.put(key, value);
                }
                params.put(at, values);
            }
            Map<long[], byte[]> tiles = new LinkedHashMap<>();
            int tileCount = version >= 2 ? count(in.readInt(), checked ? count : Integer.MAX_VALUE, 64, left) : 0;
            for (int i = 0; i < tileCount; i++) {
                long[] at = {in.readInt(), in.readInt(), in.readInt()};
                byte[] bytes = new byte[count(in.readInt(), Integer.MAX_VALUE, 1, left)];
                in.readFully(bytes);
                tiles.put(at, bytes);
            }
            List<EntityCopy> entities = new ArrayList<>();
            int entityCount = version >= 3 ? count(in.readInt(), checked ? MAX_ENTITIES : Integer.MAX_VALUE, 128, left)
                    : 0;
            for (int i = 0; i < entityCount; i++) {
                double x = in.readDouble();
                double y = in.readDouble();
                double z = in.readDouble();
                float yaw = in.readFloat();
                float pitch = in.readFloat();
                int[] turn = new int[9];
                for (int j = 0; j < 9; j++) {
                    turn[j] = in.readInt();
                }
                byte[] bytes = new byte[count(in.readInt(), Integer.MAX_VALUE, 1, left)];
                in.readFully(bytes);
                entities.add(new EntityCopy(x, y, z, yaw, pitch, turn, bytes));
            }
            return new Raw(bounds, palette, cells, params, tiles, entities);
        }
    }

    /** A count read from a file, refused if negative, above {@code max}, or past what may still be allocated. */
    private static int count(int n, long max, long unit, long[] left) throws IOException {
        if (n < 0 || n > max) {
            throw new IOException("damaged file");
        }
        spend(left, unit * n);
        return n;
    }

    private static void spend(long[] left, long bytes) throws IOException {
        left[0] -= bytes;
        if (left[0] < 0) {
            throw new IOException("too large");
        }
    }

    private record Built(Clipboard clipboard, int unknown) {
    }

    /** Rebuilds the blocks; a state this version does not know (a block renamed by an update) becomes air. */
    private static Built build(Raw raw) {
        List<BlockData> states = new ArrayList<>();
        BlockData air = Material.AIR.createBlockData();
        boolean[] unknownIds = new boolean[raw.palette().size()];
        for (String state : raw.palette()) {
            try {
                states.add(Bukkit.createBlockData(state));
            } catch (IllegalArgumentException e) {
                unknownIds[states.size()] = true;
                states.add(air);
            }
        }
        int unknown = 0;
        Long2ObjectOpenHashMap<BlockData> cells = new Long2ObjectOpenHashMap<>(raw.cells().length / 4);
        int[] c = raw.cells();
        for (int i = 0; i < c.length; i += 4) {
            cells.put(Keys.pack(c[i], c[i + 1], c[i + 2]), states.get(c[i + 3]));
            if (unknownIds[c[i + 3]]) {
                unknown++;
            }
        }
        Long2ObjectOpenHashMap<Map<String, String>> params = new Long2ObjectOpenHashMap<>();
        raw.params().forEach((at, values) -> params.put(Keys.pack((int) at[0], (int) at[1], (int) at[2]), values));
        Long2ObjectOpenHashMap<BlockState> tiles = new Long2ObjectOpenHashMap<>();
        raw.tiles().forEach((at, bytes) -> {
            long key = Keys.pack((int) at[0], (int) at[1], (int) at[2]);
            BlockState state = cells.containsKey(key) ? decode(bytes) : null;
            if (state != null) {
                tiles.put(key, state);
            }
        });
        return new Built(Clipboard.of(cells, params, tiles, raw.entities(), raw.bounds()), unknown);
    }

    /**
     * Reads a file brought from elsewhere: a WorldEdit schematic ({@code .schem}) or Trowel's own
     * ({@code .tsch}). Read off the main thread, blocks rebuilt on it; {@code done} gets the
     * clipboard and a note (blocks unknown to this version), {@code failed} the reason.
     *
     * @param maxVolume larger schematics are refused
     */
    public void read(byte[] bytes, long maxVolume, java.util.function.BiConsumer<Clipboard, String> done,
                     Consumer<String> failed) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Object read;
            try {
                read = parse(bytes, maxVolume);
            } catch (Throwable e) {
                String reason = reason(e, "could not read the file");
                Bukkit.getScheduler().runTask(plugin, () -> failed.accept(reason));
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                Built built;
                try {
                    built = read instanceof Raw raw ? build(raw) : build((SpongeSchematic.Imported) read);
                } catch (Throwable e) {
                    failed.accept(reason(e, "could not read the file"));
                    return;
                }
                done.accept(built.clipboard(), built.unknown() == 0 ? null : built.unknown()
                        + " block(s) do not exist in this version: replaced by air.");
            });
        });
    }

    /** A {@link Raw} or a {@link SpongeSchematic.Imported}. */
    static Object parse(byte[] bytes, long maxVolume) throws IOException {
        int head;
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new java.io.ByteArrayInputStream(bytes)))) {
            head = in.readInt();
        } catch (java.util.zip.ZipException e) {
            throw new IOException("not a schematic: .schem (WorldEdit) or .tsch (Trowel) expected");
        }
        if (head == MAGIC) {
            return read(new java.io.ByteArrayInputStream(bytes), maxVolume);
        }
        Map<String, Object> root = Nbt.readGzip(bytes, maxVolume * 16 + (64L << 20));
        if (!SpongeSchematic.is(root)) {
            throw new IOException(root.containsKey("Materials") ? "old MCEdit .schematic, save it again as .schem"
                    : root.containsKey("Regions") ? "Litematica files cannot be imported yet, use a .schem"
                    : "not a schematic: .schem (WorldEdit) or .tsch (Trowel) expected");
        }
        return SpongeSchematic.read(root, maxVolume);
    }

    /** Rebuilds a WorldEdit schematic; block data goes through the item that carries it, which Paper upgrades. */
    private static Built build(SpongeSchematic.Imported imported) {
        List<BlockData> states = new ArrayList<>();
        BlockData air = Material.AIR.createBlockData();
        java.util.Set<Integer> unknownIds = new java.util.HashSet<>();
        for (String state : imported.palette()) {
            try {
                states.add(Bukkit.createBlockData(state));
            } catch (IllegalArgumentException e) {
                unknownIds.add(states.size());
                states.add(air);
            }
        }
        int unknown = 0;
        Long2ObjectOpenHashMap<BlockData> cells = new Long2ObjectOpenHashMap<>(imported.cells().length / 4);
        int[] c = imported.cells();
        for (int i = 0; i < c.length; i += 4) {
            cells.put(Keys.pack(c[i], c[i + 1], c[i + 2]), states.get(c[i + 3]));
            if (unknownIds.contains(c[i + 3])) {
                unknown++;
            }
        }
        Long2ObjectOpenHashMap<BlockState> tiles = new Long2ObjectOpenHashMap<>();
        imported.tiles().forEach((key, nbt) -> {
            BlockData data = cells.get((long) key);
            if (data == null || data.getMaterial().isAir()) {
                return;
            }
            Material item = data.getPlacementMaterial();
            if (!item.isItem() || item.isAir()) {
                return;
            }
            try {
                BlockState state = decode(TileNbt.toItem(nbt, item.getKey().toString(),
                        TileNbt.blockEntityId(data.getAsString()), imported.dataVersion()));
                if (state != null) {
                    tiles.put((long) key, state);
                }
            } catch (IOException ignored) {
                // A block whose data cannot be read keeps its block, empty.
            }
        });
        return new Built(Clipboard.of(cells, new Long2ObjectOpenHashMap<>(), tiles, imported.entities(),
                imported.bounds()), unknown);
    }

    // ------------------------------------------------------------------ removing

    /** @return the reason for refusing, or {@code null} */
    public String delete(String name, UUID requester, boolean admin) {
        String key = name.toLowerCase(Locale.ROOT);
        Entry entry = index.get(key);
        if (entry == null) {
            return "Unknown schematic: " + key + ".";
        }
        if (!entry.author().equals(requester) && !admin) {
            return "Only " + entry.authorName() + " can delete " + key + ".";
        }
        index.remove(key);
        saveIndex();
        new File(folder, key + ".tsch").delete();
        return null;
    }

    // ----------------------------------------------------------------- thumbnail

    /**
     * Top view: for each column, the color of the highest block, a bit lighter when higher.
     * Reduced to {@value #THUMBNAIL} cells per side, hex encoded (dashes: empty).
     */
    public static String thumbnail(Clipboard clipboard) {
        Box b = clipboard.bounds();
        int w = Math.min(THUMBNAIL, b.width());
        int d = Math.min(THUMBNAIL, b.depth());
        StringBuilder out = new StringBuilder().append(w).append(';').append(d).append(';');
        for (int pz = 0; pz < d; pz++) {
            for (int px = 0; px < w; px++) {
                int x = b.minX() + px * b.width() / w;
                int z = b.minZ() + pz * b.depth() / d;
                int rgb = -1;
                for (int y = b.maxY(); y >= b.minY() && rgb < 0; y--) {
                    BlockData data = clipboard.at(x, y, z);
                    if (data != null && !data.getMaterial().isAir()) {
                        int base = Colors.rgb(data.getMaterial());
                        if (base >= 0) {
                            double light = 0.65 + 0.35 * (y - b.minY() + 1) / b.height();
                            rgb = shade(base, light);
                        }
                    }
                }
                out.append(rgb < 0 ? "------" : String.format("%06x", rgb));
            }
        }
        return out.toString();
    }

    private static int shade(int rgb, double f) {
        int r = (int) Math.min(255, ((rgb >> 16) & 255) * f);
        int g = (int) Math.min(255, ((rgb >> 8) & 255) * f);
        int b = (int) Math.min(255, (rgb & 255) * f);
        return (r << 16) | (g << 8) | b;
    }

    /** The thumbnail as lines of colored squares, for chat or a tooltip. */
    public static Component render(String code) {
        String[] parts = code == null ? new String[0] : code.split(";", 3);
        if (parts.length < 3) {
            return Component.text("(no thumbnail)");
        }
        int w;
        int d;
        try {
            w = Integer.parseInt(parts[0]);
            d = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return Component.text("(no thumbnail)");
        }
        String pixels = parts[2];
        Component out = Component.empty();
        for (int z = 0; z < d; z++) {
            if (z > 0) {
                out = out.append(Component.newline());
            }
            for (int x = 0; x < w; x++) {
                int at = (z * w + x) * 6;
                if (at + 6 > pixels.length()) {
                    break;
                }
                String hex = pixels.substring(at, at + 6);
                int rgb = hex.startsWith("-") ? 0x1c1c1c : Integer.parseInt(hex, 16);
                out = out.append(Component.text("█", TextColor.color(rgb)));
            }
        }
        return out;
    }
}
