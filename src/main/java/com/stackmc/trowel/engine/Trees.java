package com.stackmc.trowel.engine;

import com.stackmc.trowel.api.Keys;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import org.bukkit.Axis;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.type.Leaves;

import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Procedural trees: a skeleton of branches drawn as tapering cylinders, and leaves in irregular
 * clusters at their ends. Each species has its own silhouette; the same seed gives the same tree.
 *
 * <p>Leaves are persistent (they never decay). Pure computation: callable off the main thread
 * once the block data are made.</p>
 */
public final class Trees {

    public enum Species {
        OAK("oak", Material.OAK_LOG, Material.OAK_LEAVES, 12),
        BIRCH("birch", Material.BIRCH_LOG, Material.BIRCH_LEAVES, 13),
        SPRUCE("spruce", Material.SPRUCE_LOG, Material.SPRUCE_LEAVES, 16),
        PINE("pine", Material.SPRUCE_LOG, Material.SPRUCE_LEAVES, 20),
        JUNGLE("jungle", Material.JUNGLE_LOG, Material.JUNGLE_LEAVES, 22),
        ACACIA("acacia", Material.ACACIA_LOG, Material.ACACIA_LEAVES, 10),
        DARK_OAK("dark_oak", Material.DARK_OAK_LOG, Material.DARK_OAK_LEAVES, 11),
        CHERRY("cherry", Material.CHERRY_LOG, Material.CHERRY_LEAVES, 10),
        WILLOW("willow", Material.OAK_LOG, Material.OAK_LEAVES, 12),
        PALM("palm", Material.JUNGLE_LOG, Material.JUNGLE_LEAVES, 12),
        MANGROVE("mangrove", Material.MANGROVE_LOG, Material.MANGROVE_LEAVES, 11),
        DEAD("dead", Material.OAK_LOG, null, 10);

        private final String id;
        private final Material log;
        private final Material leaves;
        private final int size;

        Species(String id, Material log, Material leaves, int size) {
            this.id = id;
            this.log = log;
            this.leaves = leaves;
            this.size = size;
        }

        public String id() {
            return id;
        }

        /** The usual height, in blocks. */
        public int size() {
            return size;
        }

        public static Species parse(String raw) {
            String lower = raw.toLowerCase(Locale.ROOT);
            for (Species species : values()) {
                if (species.id.equals(lower)) {
                    return species;
                }
            }
            return null;
        }

        public static List<String> ids() {
            return java.util.Arrays.stream(values()).map(Species::id).toList();
        }
    }

    private static final java.util.Map<Species, Materials> MATERIALS = new java.util.EnumMap<>(Species.class);

    /** Makes the blocks of every species. Main thread, once at startup. */
    public static synchronized void prepare() {
        for (Species species : Species.values()) {
            MATERIALS.computeIfAbsent(species, Materials::of);
        }
    }

    public static synchronized Materials materials(Species species) {
        return MATERIALS.computeIfAbsent(species, Materials::of);
    }

    /** Blocks of one species, made on the main thread once. */
    public record Materials(BlockData[] logs, BlockData leaves) {
        public static Materials of(Species species) {
            BlockData[] logs = new BlockData[3];
            Axis[] axes = {Axis.X, Axis.Y, Axis.Z};
            for (int i = 0; i < 3; i++) {
                BlockData data = species.log.createBlockData();
                if (data instanceof Orientable orientable) {
                    orientable.setAxis(axes[i]);
                }
                logs[i] = data;
            }
            BlockData leaves = null;
            if (species.leaves != null) {
                leaves = species.leaves.createBlockData();
                if (leaves instanceof Leaves l) {
                    l.setPersistent(true);
                }
            }
            return new Materials(logs, leaves);
        }
    }

    private final Species species;
    private final Materials materials;
    private final Random random;
    private final int height;
    private final Long2ObjectLinkedOpenHashMap<BlockData> logs = new Long2ObjectLinkedOpenHashMap<>();
    private final Long2ObjectLinkedOpenHashMap<BlockData> leaves = new Long2ObjectLinkedOpenHashMap<>();

    private Trees(Species species, Materials materials, int height, long seed) {
        this.species = species;
        this.materials = materials;
        this.height = Math.max(4, height);
        this.random = new Random(seed);
    }

    /**
     * A tree standing on the block below {@code (x, y, z)}: logs win over leaves.
     *
     * @return block per position, logs last
     */
    public static Long2ObjectLinkedOpenHashMap<BlockData> grow(Species species, int height, long seed, int x, int y,
                                                               int z) {
        return grow(species, materials(species), height, seed, x, y, z);
    }

    static Long2ObjectLinkedOpenHashMap<BlockData> grow(Species species, Materials materials, int height, long seed,
                                                        int x, int y, int z) {
        Trees tree = new Trees(species, materials, height, seed);
        tree.build(x, y, z);
        Long2ObjectLinkedOpenHashMap<BlockData> out = new Long2ObjectLinkedOpenHashMap<>(tree.leaves);
        out.putAll(tree.logs);
        return out;
    }

    private void build(int x, int y, int z) {
        double h = height;
        switch (species) {
            case OAK -> broad(x, y, z, h, 0.45, 4, 2, 0.55, 0.32);
            case DARK_OAK -> broad(x, y, z, h, 0.45, 5, 2, 0.5, 0.36);
            case CHERRY -> broad(x, y, z, h, 0.4, 4, 1, 0.7, 0.34);
            case MANGROVE -> {
                roots(x, y, z, h);
                broad(x, y + 2, z, h - 2, 0.45, 4, 2, 0.5, 0.28);
            }
            case WILLOW -> {
                broad(x, y, z, h, 0.5, 5, 1, 0.5, 0.3);
                droop(h);
            }
            case DEAD -> broad(x, y, z, h, 0.5, 3, 2, 0.6, 0);
            case BIRCH, JUNGLE -> tall(x, y, z, h);
            case ACACIA -> acacia(x, y, z, h);
            case SPRUCE -> conifer(x, y, z, h, 0.15, 0.32);
            case PINE -> conifer(x, y, z, h, 0.6, 0.2);
            case PALM -> palm(x, y, z, h);
        }
    }

    // ------------------------------------------------------------- silhouettes

    /** A trunk that forks into branches, each ending in a leaf cluster: oak, dark oak, cherry, willow, dead. */
    private void broad(int x, int y, int z, double h, double trunkPart, int branches, int depth, double spread,
                       double crown) {
        double trunk = h * trunkPart;
        double radius = trunkRadius(h);
        double lean = random.nextDouble() * Math.PI * 2;
        double leanAmount = 0.08 + random.nextDouble() * 0.1;
        double[] top = {x + 0.5 + Math.cos(lean) * trunk * leanAmount, y + trunk, z + 0.5 + Math.sin(lean) * trunk * leanAmount};
        segment(x + 0.5, y, z + 0.5, top[0], top[1], top[2], radius, radius * 0.8);
        double reach = h - trunk;
        for (int i = 0; i < branches; i++) {
            double yaw = (i + random.nextDouble() * 0.6) / branches * Math.PI * 2;
            double pitch = 0.45 + random.nextDouble() * 0.5;
            branch(top, yaw, pitch, reach * (0.7 + random.nextDouble() * 0.35), radius * 0.6, depth, spread, crown * h);
        }
        if (crown > 0) {
            cluster(top[0], top[1] + reach * 0.4, top[2], crown * h * 0.9);
        }
    }

    private void branch(double[] from, double yaw, double pitch, double length, double radius, int depth,
                        double spread, double leafRadius) {
        double dx = Math.cos(yaw) * Math.cos(pitch);
        double dy = Math.sin(pitch);
        double dz = Math.sin(yaw) * Math.cos(pitch);
        double[] to = {from[0] + dx * length, from[1] + dy * length, from[2] + dz * length};
        segment(from[0], from[1], from[2], to[0], to[1], to[2], radius, radius * 0.7);
        if (depth <= 0) {
            if (leafRadius > 0) {
                cluster(to[0], to[1], to[2], leafRadius * (0.75 + random.nextDouble() * 0.4));
            }
            return;
        }
        int children = 2 + random.nextInt(2);
        for (int i = 0; i < children; i++) {
            double childYaw = yaw + (random.nextDouble() - 0.5) * 2 * spread * 1.6;
            double childPitch = Math.max(0.05, Math.min(1.3, pitch + (random.nextDouble() - 0.4) * spread));
            branch(to, childYaw, childPitch, length * (0.55 + random.nextDouble() * 0.2), radius * 0.6, depth - 1,
                    spread, leafRadius * 0.8);
        }
        if (leafRadius > 0 && random.nextDouble() < 0.4) {
            cluster(to[0], to[1], to[2], leafRadius * 0.6);
        }
    }

    /** A straight thin trunk, a few short branches near the top, a long crown: birch, jungle. */
    private void tall(int x, int y, int z, double h) {
        double radius = species == Species.JUNGLE ? trunkRadius(h) : Math.min(0.5, trunkRadius(h));
        segment(x + 0.5, y, z + 0.5, x + 0.5, y + h * 0.92, z + 0.5, radius, radius * 0.8);
        double crown = h * (species == Species.JUNGLE ? 0.22 : 0.2);
        double[] top = {x + 0.5, y + h * 0.75, z + 0.5};
        int branches = species == Species.JUNGLE ? 5 : 3;
        for (int i = 0; i < branches; i++) {
            double start = h * (0.55 + random.nextDouble() * 0.3);
            double[] from = {x + 0.5, y + start, z + 0.5};
            double yaw = random.nextDouble() * Math.PI * 2;
            branch(from, yaw, 0.5 + random.nextDouble() * 0.4, h * 0.18, Math.max(0.3, radius * 0.5), 0, 0.4, crown * 0.7);
        }
        ellipsoid(top[0], top[1] + crown * 0.3, top[2], crown, crown * 1.4, crown);
    }

    /** A bent trunk forking into flat umbrella crowns. */
    private void acacia(int x, int y, int z, double h) {
        double radius = trunkRadius(h) * 0.8;
        double yaw = random.nextDouble() * Math.PI * 2;
        double[] bend = {x + 0.5 + Math.cos(yaw) * h * 0.15, y + h * 0.45, z + 0.5 + Math.sin(yaw) * h * 0.15};
        segment(x + 0.5, y, z + 0.5, bend[0], bend[1], bend[2], radius, radius * 0.8);
        int forks = 2 + random.nextInt(2);
        for (int i = 0; i < forks; i++) {
            double a = yaw + Math.PI + (i - (forks - 1) / 2.0) * 1.4 + (random.nextDouble() - 0.5) * 0.5;
            double length = h * (0.4 + random.nextDouble() * 0.2);
            double[] end = {bend[0] + Math.cos(a) * length * 0.7, bend[1] + length * 0.75, bend[2] + Math.sin(a) * length * 0.7};
            segment(bend[0], bend[1], bend[2], end[0], end[1], end[2], radius * 0.7, radius * 0.5);
            disc(end[0], end[1] + 1, end[2], h * (0.3 + random.nextDouble() * 0.1), 2);
        }
    }

    /** Spruce and pine: a straight trunk, leaves in tiers that shrink towards the top. */
    private void conifer(int x, int y, int z, double h, double bare, double width) {
        double radius = trunkRadius(h) * 0.9;
        segment(x + 0.5, y, z + 0.5, x + 0.5, y + h, z + 0.5, radius, 0.3);
        double start = h * bare;
        double maxRadius = h * width;
        double step = 1;
        for (double ly = start; ly <= h; ly += step) {
            double t = (ly - start) / Math.max(1, h - start);
            double r = species == Species.PINE ? maxRadius * Math.sin(Math.PI * Math.min(1, t * 0.9 + 0.1))
                    : maxRadius * (1 - t) + 0.6;
            // Spruce tiers: every other layer a bit wider, for the jagged outline.
            if (species == Species.SPRUCE && ((int) ly % 2 == 0)) {
                r *= 0.75;
            }
            disc(x + 0.5, y + ly, z + 0.5, Math.max(0.6, r), 1);
        }
        leaf(x, y + (int) Math.round(h) + 1, z);
    }

    /** A curved trunk with fronds that arc down. */
    private void palm(int x, int y, int z, double h) {
        double yaw = random.nextDouble() * Math.PI * 2;
        double curve = h * (0.15 + random.nextDouble() * 0.15);
        double px = x + 0.5;
        double py = y;
        double pz = z + 0.5;
        int steps = (int) Math.ceil(h);
        double radius = Math.min(0.6, trunkRadius(h));
        for (int i = 1; i <= steps; i++) {
            double t = i / (double) steps;
            double nx = x + 0.5 + Math.cos(yaw) * curve * t * t;
            double ny = y + h * t;
            double nz = z + 0.5 + Math.sin(yaw) * curve * t * t;
            segment(px, py, pz, nx, ny, nz, radius, radius);
            px = nx;
            py = ny;
            pz = nz;
        }
        int fronds = 6 + random.nextInt(3);
        double length = h * 0.45;
        for (int i = 0; i < fronds; i++) {
            double a = i * Math.PI * 2 / fronds + random.nextDouble() * 0.3;
            for (double s = 0; s <= length; s += 0.5) {
                double t = s / length;
                double fx = px + Math.cos(a) * s;
                double fy = py + 0.6 * length * (t * (1 - 1.6 * t));
                double fz = pz + Math.sin(a) * s;
                leaf((int) Math.floor(fx), (int) Math.floor(fy), (int) Math.floor(fz));
                if (t < 0.7) {
                    leaf((int) Math.floor(fx - Math.sin(a) * 0.8), (int) Math.floor(fy), (int) Math.floor(fz + Math.cos(a) * 0.8));
                    leaf((int) Math.floor(fx + Math.sin(a) * 0.8), (int) Math.floor(fy), (int) Math.floor(fz - Math.cos(a) * 0.8));
                }
            }
        }
        cluster(px, py, pz, 1.4);
    }

    /** Mangrove: arched roots around the base. */
    private void roots(int x, int y, int z, double h) {
        int count = 4 + random.nextInt(3);
        double radius = Math.max(0.3, trunkRadius(h) * 0.5);
        for (int i = 0; i < count; i++) {
            double a = i * Math.PI * 2 / count + random.nextDouble() * 0.4;
            double reach = 2 + random.nextDouble() * h * 0.2;
            double mx = x + 0.5 + Math.cos(a) * reach * 0.5;
            double mz = z + 0.5 + Math.sin(a) * reach * 0.5;
            segment(x + 0.5, y + 2.5, z + 0.5, mx, y + 1.5, mz, radius, radius);
            segment(mx, y + 1.5, mz, x + 0.5 + Math.cos(a) * reach, y - 1, z + 0.5 + Math.sin(a) * reach, radius, radius);
        }
    }

    /** Willow: strands of leaves hanging from the underside of the crown. */
    private void droop(double h) {
        long[] keys = leaves.keySet().toLongArray();
        for (long key : keys) {
            int lx = Keys.x(key);
            int ly = Keys.y(key);
            int lz = Keys.z(key);
            if (leaves.containsKey(Keys.pack(lx, ly - 1, lz)) || random.nextDouble() > 0.55) {
                continue;
            }
            int length = 1 + random.nextInt(Math.max(2, (int) (h * 0.45)));
            for (int i = 1; i <= length; i++) {
                leaf(lx, ly - i, lz);
            }
        }
    }

    // ----------------------------------------------------------------- drawing

    private static double trunkRadius(double h) {
        return Math.max(0.3, Math.min(3, h / 14));
    }

    /** A tapering cylinder of logs, oriented along its main axis. */
    private void segment(double x1, double y1, double z1, double x2, double y2, double z2, double r1, double r2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double dz = z2 - z1;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        int axis = Math.abs(dy) >= Math.abs(dx) && Math.abs(dy) >= Math.abs(dz) ? 1 : Math.abs(dx) >= Math.abs(dz) ? 0 : 2;
        BlockData log = materials.logs()[axis];
        int steps = Math.max(1, (int) Math.ceil(length * 2));
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            double cx = x1 + dx * t;
            double cy = y1 + dy * t;
            double cz = z1 + dz * t;
            double r = r1 + (r2 - r1) * t;
            if (r < 0.75) {
                logs.put(Keys.pack((int) Math.floor(cx), (int) Math.floor(cy), (int) Math.floor(cz)), log);
                continue;
            }
            int ir = (int) Math.ceil(r);
            for (int ox = -ir; ox <= ir; ox++) {
                for (int oy = -ir; oy <= ir; oy++) {
                    for (int oz = -ir; oz <= ir; oz++) {
                        if (ox * ox + oy * oy + oz * oz <= r * r) {
                            logs.put(Keys.pack((int) Math.floor(cx + ox), (int) Math.floor(cy + oy),
                                    (int) Math.floor(cz + oz)), log);
                        }
                    }
                }
            }
        }
    }

    /** An irregular ball of leaves, denser in the middle. */
    private void cluster(double cx, double cy, double cz, double r) {
        ellipsoid(cx, cy, cz, r, r * 0.8, r);
    }

    private void ellipsoid(double cx, double cy, double cz, double rx, double ry, double rz) {
        if (materials.leaves() == null) {
            return;
        }
        int ix = (int) Math.ceil(rx);
        int iy = (int) Math.ceil(ry);
        int iz = (int) Math.ceil(rz);
        for (int ox = -ix; ox <= ix; ox++) {
            for (int oy = -iy; oy <= iy; oy++) {
                for (int oz = -iz; oz <= iz; oz++) {
                    double d = (ox * ox) / (rx * rx) + (oy * oy) / (ry * ry) + (oz * oz) / (rz * rz);
                    double edge = 0.65 + random.nextDouble() * 0.45;
                    if (d <= edge) {
                        leaf((int) Math.floor(cx + ox), (int) Math.floor(cy + oy), (int) Math.floor(cz + oz));
                    }
                }
            }
        }
    }

    /** A flat layer of leaves, {@code thickness} blocks high, with a ragged edge. */
    private void disc(double cx, double cy, double cz, double r, int thickness) {
        int ir = (int) Math.ceil(r);
        for (int ox = -ir; ox <= ir; ox++) {
            for (int oz = -ir; oz <= ir; oz++) {
                double d = Math.sqrt(ox * ox + oz * oz);
                for (int t = 0; t < thickness; t++) {
                    double limit = r * (t == thickness - 1 && thickness > 1 ? 0.7 : 1) * (0.8 + random.nextDouble() * 0.3);
                    if (d <= limit) {
                        leaf((int) Math.floor(cx + ox), (int) Math.floor(cy) + t, (int) Math.floor(cz + oz));
                    }
                }
            }
        }
    }

    private void leaf(int x, int y, int z) {
        if (materials.leaves() != null) {
            leaves.put(Keys.pack(x, y, z), materials.leaves());
        }
    }

    /** Where a tree may grow: the ground under its foot. */
    public static boolean ground(Material type) {
        return switch (type) {
            case GRASS_BLOCK, DIRT, COARSE_DIRT, PODZOL, ROOTED_DIRT, MYCELIUM, MOSS_BLOCK, MUD, MUDDY_MANGROVE_ROOTS,
                 SAND, RED_SAND, SNOW_BLOCK, PALE_MOSS_BLOCK -> true;
            default -> false;
        };
    }

    /**
     * Puts the tree in the change set, where it does not take the place of the terrain.
     *
     * @return the number of blocks offered
     */
    public static int place(ChangeSet changes, BlockView view, Species species, int height, long seed, int x, int y,
                            int z) {
        Long2ObjectLinkedOpenHashMap<BlockData> blocks = grow(species, height, seed, x, y, z);
        int count = 0;
        for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<BlockData> entry : blocks.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            int bx = Keys.x(key);
            int by = Keys.y(key);
            int bz = Keys.z(key);
            boolean log = entry.getValue().getMaterial() != (species.leaves == null ? null : species.leaves);
            Material there = view.type(bx, by, bz);
            // Logs may sink their roots into the ground; leaves only fill air and plants.
            if (replaceable(there) || log && by < y && !there.isAir()) {
                changes.set(bx, by, bz, entry.getValue());
                count++;
            }
        }
        return count;
    }

    /** What a tree may take the place of: air and plants, not the terrain. */
    public static boolean replaceable(Material type) {
        return type.isAir() || (!type.isSolid() && type != Material.WATER && type != Material.LAVA)
                || org.bukkit.Tag.LEAVES.isTagged(type);
    }
}
