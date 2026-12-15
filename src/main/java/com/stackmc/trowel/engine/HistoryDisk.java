package com.stackmc.trowel.engine;

import com.stackmc.trowel.SchematicLibrary;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Biome;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.Plugin;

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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The older part of each player's history, on disk: {@code history/<player>/<n>.bin}, the highest
 * number the most recent. Operations leaving the memory history are written here instead of being
 * forgotten, and come back when //undo reaches them, even after a restart.
 *
 * <p>Files are written and read in order on one thread of their own; block data, block contents
 * and biomes are turned into objects on the main thread.</p>
 */
public final class HistoryDisk {

    private static final int MAGIC = 0x54484953;
    private static final int VERSION = 1;

    private final Plugin plugin;
    private final File root;
    private final ExecutorService io = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Trowel history");
        thread.setDaemon(true);
        return thread;
    });
    /** Files per player, oldest first, as this server knows them. */
    private final Map<UUID, List<Long>> files = new HashMap<>();
    private int keep;

    public HistoryDisk(Plugin plugin, int keep) {
        this.plugin = plugin;
        this.root = new File(plugin.getDataFolder(), "history");
        this.keep = keep;
    }

    public void keep(int keep) {
        this.keep = keep;
    }

    private List<Long> of(UUID player) {
        return files.computeIfAbsent(player, id -> {
            List<Long> found = new ArrayList<>();
            File[] list = new File(root, id.toString()).listFiles((dir, name) -> name.endsWith(".bin"));
            if (list != null) {
                for (File file : list) {
                    try {
                        found.add(Long.parseLong(file.getName().substring(0, file.getName().length() - 4)));
                    } catch (NumberFormatException ignored) {
                        // Not one of ours.
                    }
                }
            }
            found.sort(null);
            return found;
        });
    }

    /** Operations of this player waiting on disk. Main thread. */
    public int count(UUID player) {
        return of(player).size();
    }

    /**
     * Writes this operation as the most recent one on disk. Main thread; the writing itself happens
     * in the background, or right away when {@code now} (the server is stopping).
     */
    public void push(UUID player, Batch batch, boolean now) {
        if (keep <= 0) {
            return;
        }
        List<Long> list = of(player);
        long number = list.isEmpty() ? 1 : list.getLast() + 1;
        list.add(number);
        List<Long> dropped = new ArrayList<>();
        while (list.size() > keep) {
            dropped.add(list.removeFirst());
        }
        Encoded encoded = encode(batch);
        File folder = new File(root, player.toString());
        Runnable write = () -> {
            try {
                write(new File(folder, number + ".bin"), encoded);
                for (long old : dropped) {
                    Files.deleteIfExists(new File(folder, old + ".bin").toPath());
                }
            } catch (IOException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Could not write the history of " + player, e);
            }
        };
        if (now) {
            write.run();
        } else {
            io.execute(write);
        }
    }

    /**
     * Takes the most recent operation off the disk. {@code done} gets it on the main thread, or
     * {@code null} if the file could not be read (it is dropped).
     */
    public void pop(UUID player, Consumer<Batch> done) {
        List<Long> list = of(player);
        if (list.isEmpty()) {
            done.accept(null);
            return;
        }
        long number = list.removeLast();
        File file = new File(new File(root, player.toString()), number + ".bin");
        io.execute(() -> {
            Encoded read = null;
            try {
                read = read(file);
            } catch (IOException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Could not read " + file + ", that operation is forgotten", e);
            }
            try {
                Files.deleteIfExists(file.toPath());
            } catch (IOException ignored) {
                // Read already; a leftover file is harmless.
            }
            Encoded result = read;
            Bukkit.getScheduler().runTask(plugin, () -> {
                Batch batch = null;
                try {
                    batch = result == null ? null : decode(result);
                } catch (RuntimeException e) {
                    plugin.getLogger().log(Level.WARNING, "Could not rebuild " + file, e);
                }
                done.accept(batch);
            });
        });
    }

    /** Finishes the writes under way. */
    public void close() {
        io.shutdown();
        try {
            io.awaitTermination(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ format

    /** A batch as plain values, ready to write or just read. */
    record Encoded(UUID world, String stroke, String label, long createdAt,
                   Map<Long, String> before, Map<Long, String> after,
                   Map<Long, Map<String, String>> paramsBefore, Map<Long, Map<String, String>> paramsAfter,
                   Map<Long, byte[]> tilesBefore, Map<Long, byte[]> tilesAfter,
                   List<EntityCopy.Live> added, List<EntityCopy.Live> removed,
                   Map<Long, String> biomesBefore, Map<Long, String> biomesAfter) {
    }

    private static Encoded encode(Batch b) {
        return new Encoded(b.world, b.stroke, b.label, b.createdAt, states(b.before), states(b.after),
                new LinkedHashMap<>(b.paramsBefore), new LinkedHashMap<>(b.paramsAfter),
                tiles(b.tilesBefore), tiles(b.tilesAfter), List.copyOf(b.entitiesAdded), List.copyOf(b.entitiesRemoved),
                biomes(b.biomesBefore), biomes(b.biomesAfter));
    }

    private static Map<Long, String> states(Long2ObjectMap<BlockData> map) {
        Map<Long, String> out = new HashMap<>(map.size() * 2);
        map.long2ObjectEntrySet().forEach(e -> out.put(e.getLongKey(), e.getValue().getAsString()));
        return out;
    }

    private static Map<Long, byte[]> tiles(Long2ObjectMap<BlockState> map) {
        Map<Long, byte[]> out = new HashMap<>();
        map.long2ObjectEntrySet().forEach(e -> {
            byte[] bytes = e.getValue() == null ? null : SchematicLibrary.encode(e.getValue());
            if (bytes != null) {
                out.put(e.getLongKey(), bytes);
            }
        });
        return out;
    }

    private static Map<Long, String> biomes(Long2ObjectMap<Biome> map) {
        Map<Long, String> out = new HashMap<>();
        map.long2ObjectEntrySet().forEach(e -> out.put(e.getLongKey(), e.getValue().getKey().asString()));
        return out;
    }

    private static Batch decode(Encoded e) {
        Batch b = new Batch(e.world(), e.stroke(), Integer.MIN_VALUE / 2, e.label(), e.createdAt());
        Map<String, BlockData> made = new HashMap<>();
        e.before().forEach((key, state) -> b.before.put((long) key, made.computeIfAbsent(state, Bukkit::createBlockData)));
        e.after().forEach((key, state) -> b.after.put((long) key, made.computeIfAbsent(state, Bukkit::createBlockData)));
        e.paramsBefore().forEach((key, values) -> b.paramsBefore.put((long) key, values));
        e.paramsAfter().forEach((key, values) -> b.paramsAfter.put((long) key, values));
        e.tilesBefore().forEach((key, bytes) -> b.tilesBefore.put((long) key, SchematicLibrary.decode(bytes)));
        e.tilesAfter().forEach((key, bytes) -> b.tilesAfter.put((long) key, SchematicLibrary.decode(bytes)));
        b.entitiesAdded.addAll(e.added());
        b.entitiesRemoved.addAll(e.removed());
        var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME);
        e.biomesBefore().forEach((key, name) -> {
            Biome biome = registry.get(NamespacedKey.fromString(name));
            if (biome != null) {
                b.biomesBefore.put((long) key, biome);
            }
        });
        e.biomesAfter().forEach((key, name) -> {
            Biome biome = registry.get(NamespacedKey.fromString(name));
            if (biome != null) {
                b.biomesAfter.put((long) key, biome);
            }
        });
        return b;
    }

    static void write(File file, Encoded e) throws IOException {
        file.getParentFile().mkdirs();
        File temporary = new File(file.getParentFile(), file.getName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                new GZIPOutputStream(new FileOutputStream(temporary))))) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeLong(e.world().getMostSignificantBits());
            out.writeLong(e.world().getLeastSignificantBits());
            nullable(out, e.stroke());
            nullable(out, e.label());
            out.writeLong(e.createdAt());
            Map<String, Integer> palette = new LinkedHashMap<>();
            e.before().values().forEach(state -> palette.putIfAbsent(state, palette.size()));
            e.after().values().forEach(state -> palette.putIfAbsent(state, palette.size()));
            out.writeInt(palette.size());
            for (String state : palette.keySet()) {
                out.writeUTF(state);
            }
            for (Map<Long, String> map : List.of(e.before(), e.after())) {
                out.writeInt(map.size());
                for (Map.Entry<Long, String> entry : map.entrySet()) {
                    out.writeLong(entry.getKey());
                    out.writeInt(palette.get(entry.getValue()));
                }
            }
            for (Map<Long, Map<String, String>> map : List.of(e.paramsBefore(), e.paramsAfter())) {
                out.writeInt(map.size());
                for (Map.Entry<Long, Map<String, String>> entry : map.entrySet()) {
                    out.writeLong(entry.getKey());
                    Map<String, String> values = entry.getValue();
                    out.writeInt(values == null ? -1 : values.size());
                    if (values != null) {
                        for (Map.Entry<String, String> value : values.entrySet()) {
                            out.writeUTF(value.getKey());
                            out.writeUTF(value.getValue());
                        }
                    }
                }
            }
            for (Map<Long, byte[]> map : List.of(e.tilesBefore(), e.tilesAfter())) {
                out.writeInt(map.size());
                for (Map.Entry<Long, byte[]> entry : map.entrySet()) {
                    out.writeLong(entry.getKey());
                    out.writeInt(entry.getValue().length);
                    out.write(entry.getValue());
                }
            }
            for (List<EntityCopy.Live> list : List.of(e.added(), e.removed())) {
                out.writeInt(list.size());
                for (EntityCopy.Live live : list) {
                    out.writeLong(live.id().getMostSignificantBits());
                    out.writeLong(live.id().getLeastSignificantBits());
                    EntityCopy c = live.copy();
                    out.writeDouble(c.x());
                    out.writeDouble(c.y());
                    out.writeDouble(c.z());
                    out.writeFloat(c.yaw());
                    out.writeFloat(c.pitch());
                    for (int i = 0; i < 9; i++) {
                        out.writeInt(c.turn()[i]);
                    }
                    out.writeInt(c.data().length);
                    out.write(c.data());
                }
            }
            for (Map<Long, String> map : List.of(e.biomesBefore(), e.biomesAfter())) {
                out.writeInt(map.size());
                for (Map.Entry<Long, String> entry : map.entrySet()) {
                    out.writeLong(entry.getKey());
                    out.writeUTF(entry.getValue());
                }
            }
        }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static Encoded read(File file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(new FileInputStream(file))))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) {
                throw new IOException("not a Trowel history file, or a newer one");
            }
            UUID world = new UUID(in.readLong(), in.readLong());
            String stroke = nullable(in);
            String label = nullable(in);
            long createdAt = in.readLong();
            String[] palette = new String[count(in, 1 << 24)];
            for (int i = 0; i < palette.length; i++) {
                palette[i] = in.readUTF();
            }
            List<Map<Long, String>> states = new ArrayList<>();
            for (int m = 0; m < 2; m++) {
                int n = count(in, 1 << 28);
                Map<Long, String> map = new HashMap<>(Math.min(n, 1 << 20) * 2);
                for (int i = 0; i < n; i++) {
                    long key = in.readLong();
                    map.put(key, palette[in.readInt()]);
                }
                states.add(map);
            }
            List<Map<Long, Map<String, String>>> params = new ArrayList<>();
            for (int m = 0; m < 2; m++) {
                int n = count(in, 1 << 24);
                Map<Long, Map<String, String>> map = new LinkedHashMap<>();
                for (int i = 0; i < n; i++) {
                    long key = in.readLong();
                    int size = in.readInt();
                    Map<String, String> values = null;
                    if (size >= 0) {
                        values = new LinkedHashMap<>();
                        for (int v = 0; v < size; v++) {
                            values.put(in.readUTF(), in.readUTF());
                        }
                    }
                    map.put(key, values);
                }
                params.add(map);
            }
            List<Map<Long, byte[]>> tiles = new ArrayList<>();
            for (int m = 0; m < 2; m++) {
                int n = count(in, 1 << 24);
                Map<Long, byte[]> map = new HashMap<>();
                for (int i = 0; i < n; i++) {
                    long key = in.readLong();
                    byte[] bytes = new byte[count(in, 1 << 26)];
                    in.readFully(bytes);
                    map.put(key, bytes);
                }
                tiles.add(map);
            }
            List<List<EntityCopy.Live>> entities = new ArrayList<>();
            for (int m = 0; m < 2; m++) {
                int n = count(in, 1 << 20);
                List<EntityCopy.Live> list = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    UUID id = new UUID(in.readLong(), in.readLong());
                    double x = in.readDouble();
                    double y = in.readDouble();
                    double z = in.readDouble();
                    float yaw = in.readFloat();
                    float pitch = in.readFloat();
                    int[] turn = new int[9];
                    for (int t = 0; t < 9; t++) {
                        turn[t] = in.readInt();
                    }
                    byte[] data = new byte[count(in, 1 << 26)];
                    in.readFully(data);
                    list.add(new EntityCopy.Live(id, new EntityCopy(x, y, z, yaw, pitch, turn, data)));
                }
                entities.add(list);
            }
            List<Map<Long, String>> biomes = new ArrayList<>();
            for (int m = 0; m < 2; m++) {
                int n = count(in, 1 << 24);
                Map<Long, String> map = new HashMap<>();
                for (int i = 0; i < n; i++) {
                    long key = in.readLong();
                    map.put(key, in.readUTF());
                }
                biomes.add(map);
            }
            return new Encoded(world, stroke, label, createdAt, states.get(0), states.get(1), params.get(0),
                    params.get(1), tiles.get(0), tiles.get(1), entities.get(0), entities.get(1), biomes.get(0),
                    biomes.get(1));
        }
    }

    private static int count(DataInputStream in, int max) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > max) {
            throw new IOException("damaged file (count " + n + ")");
        }
        return n;
    }

    private static void nullable(DataOutputStream out, String value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) {
            out.writeUTF(value);
        }
    }

    private static String nullable(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }
}
