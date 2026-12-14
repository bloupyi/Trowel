package com.stackmc.trowel.engine;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.pattern.Pattern;
import org.bukkit.Material;

import java.util.Set;
import java.util.SplittableRandom;

/**
 * Hydraulic erosion: thousands of water drops run down the relief, dig where they speed up and
 * drop their sediment where they slow down. Ravines, gullies and alluvial fans come out of it.
 *
 * <p>The classic droplet model (Hans Theobald Beyer, 2015), on the height map of the selection:
 * one height per column, so overhangs are not eroded.</p>
 */
public final class Erosion {

    private static final double INERTIA = 0.05;
    private static final double CAPACITY = 2;
    private static final double MIN_CAPACITY = 0.01;
    private static final double ERODE = 0.1;
    private static final double DEPOSIT = 0.3;
    private static final double EVAPORATE = 0.02;
    private static final double GRAVITY = 1;
    private static final double FRICTION = 0.05;
    private static final double MAX_SPEED = 3;
    private static final int LIFETIME = 48;
    private static final int RADIUS = 2;

    private Erosion() {
    }

    /**
     * Erodes the selection.
     *
     * @param intensity drops per column of the selection
     * @param deposit   what fills where sediment builds up, or {@code null} to reuse the terrain
     */
    public static Engine.Compute erode(Box box, double intensity, Pattern deposit) {
        return context -> {
            BlockView view = context.terrain();
            int w = box.width();
            int d = box.depth();
            double[] heights = new double[w * d];
            int[] original = new int[w * d];
            boolean[] active = new boolean[w * d];
            for (int i = 0; i < w; i++) {
                for (int j = 0; j < d; j++) {
                    int h = Terrain.surface(view, box.minX() + i, box.minZ() + j, box.maxY(), box.minY());
                    original[i + j * w] = h;
                    active[i + j * w] = h != Terrain.NONE;
                    heights[i + j * w] = h == Terrain.NONE ? box.minY() : h;
                }
            }
            int drops = (int) Math.min(5_000_000, Math.round(w * d * intensity));
            context.progress().phase("simulating", 100);
            simulate(heights, active, w, d, drops, new SplittableRandom(), () -> context.progress().tick(1));

            ChangeSet changes = context.changes();
            for (int i = 0; i < w; i++) {
                for (int j = 0; j < d; j++) {
                    int h = original[i + j * w];
                    if (h == Terrain.NONE) {
                        continue;
                    }
                    int target = Math.max(box.minY(), Math.min(box.maxY(), (int) Math.round(heights[i + j * w])));
                    Terrain.reshape(changes, view, box.minX() + i, box.minZ() + j, h, target,
                            target > h ? deposit : null, context.air());
                }
            }
            return changes;
        };
    }

    /**
     * Runs the drops on a height map of {@code w} by {@code d} columns ({@code heights[i + j * w]}).
     * Drops never start on, flow into or change inactive columns.
     *
     * @param percent called once for each hundredth of the drops
     */
    public static void simulate(double[] heights, boolean[] active, int w, int d, int drops,
                                SplittableRandom random, Runnable percent) {
        if (w < 3 || d < 3) {
            return;
        }
        double[][] brush = brush();
        int step = Math.max(1, drops / 100);
        for (int n = 0; n < drops; n++) {
            if (percent != null && n % step == 0 && n / step < 100) {
                percent.run();
            }
            double x = random.nextDouble(1, w - 2);
            double z = random.nextDouble(1, d - 2);
            if (!cellActive(active, w, x, z)) {
                continue;
            }
            double dx = 0;
            double dz = 0;
            double speed = 1;
            double water = 1;
            double sediment = 0;
            for (int life = 0; life < LIFETIME; life++) {
                int cx = (int) x;
                int cz = (int) z;
                double fx = x - cx;
                double fz = z - cz;
                double[] hg = heightAndGradient(heights, w, x, z);

                dx = dx * INERTIA - hg[1] * (1 - INERTIA);
                dz = dz * INERTIA - hg[2] * (1 - INERTIA);
                double len = Math.sqrt(dx * dx + dz * dz);
                if (len < 1e-9) {
                    double a = random.nextDouble(Math.PI * 2);
                    dx = Math.cos(a);
                    dz = Math.sin(a);
                } else {
                    dx /= len;
                    dz /= len;
                }
                double nx = x + dx;
                double nz = z + dz;
                if (nx < 0 || nz < 0 || nx >= w - 1 || nz >= d - 1 || !cellActive(active, w, nx, nz)) {
                    break;
                }
                double delta = heightAndGradient(heights, w, nx, nz)[0] - hg[0];
                double capacity = Math.max(-delta * speed * water * CAPACITY, MIN_CAPACITY);

                if (sediment > capacity || delta > 0) {
                    // Uphill: fill the pit behind, at most up to the next height. Otherwise drop the excess.
                    double amount = delta > 0 ? Math.min(delta, sediment) : (sediment - capacity) * DEPOSIT;
                    sediment -= amount;
                    deposit(heights, active, w, cx, cz, fx, fz, amount);
                } else {
                    double amount = Math.min((capacity - sediment) * ERODE, -delta);
                    sediment += erode(heights, active, w, d, cx, cz, fx, fz, amount, brush);
                }
                // Block slopes are steep: without friction and a cap the drops race and dig without end.
                speed = Math.min(MAX_SPEED, Math.sqrt(Math.max(0, speed * speed - delta * GRAVITY))) * (1 - FRICTION);
                water *= 1 - EVAPORATE;
                x = nx;
                z = nz;
            }
            // Where the drop stops, it leaves what it still carries.
            deposit(heights, active, w, (int) x, (int) z, x - (int) x, z - (int) z, sediment);
        }
    }

    private static boolean cellActive(boolean[] active, int w, double x, double z) {
        int i = (int) x;
        int j = (int) z;
        return active[i + j * w] && active[i + 1 + j * w] && active[i + (j + 1) * w] && active[i + 1 + (j + 1) * w];
    }

    /** Bilinear height at the point, and its gradient. */
    static double[] heightAndGradient(double[] heights, int w, double x, double z) {
        int i = (int) x;
        int j = (int) z;
        double fx = x - i;
        double fz = z - j;
        double nw = heights[i + j * w];
        double ne = heights[i + 1 + j * w];
        double sw = heights[i + (j + 1) * w];
        double se = heights[i + 1 + (j + 1) * w];
        double gx = (ne - nw) * (1 - fz) + (se - sw) * fz;
        double gz = (sw - nw) * (1 - fx) + (se - ne) * fx;
        double h = nw * (1 - fx) * (1 - fz) + ne * fx * (1 - fz) + sw * (1 - fx) * fz + se * fx * fz;
        return new double[]{h, gx, gz};
    }

    private static void deposit(double[] heights, boolean[] active, int w, int i, int j, double fx, double fz,
                                double amount) {
        add(heights, active, i + j * w, amount * (1 - fx) * (1 - fz));
        add(heights, active, i + 1 + j * w, amount * fx * (1 - fz));
        add(heights, active, i + (j + 1) * w, amount * (1 - fx) * fz);
        add(heights, active, i + 1 + (j + 1) * w, amount * fx * fz);
    }

    private static void add(double[] heights, boolean[] active, int cell, double amount) {
        if (active[cell]) {
            heights[cell] += amount;
        }
    }

    /** Takes {@code amount} from the cells around the point, more from the closest. */
    private static double erode(double[] heights, boolean[] active, int w, int d, int i, int j, double fx, double fz,
                                double amount, double[][] brush) {
        double total = 0;
        double weights = 0;
        double ci = i + fx;
        double cj = j + fz;
        for (int a = -RADIUS; a <= RADIUS + 1; a++) {
            for (int b = -RADIUS; b <= RADIUS + 1; b++) {
                int x = i + a;
                int z = j + b;
                if (x < 0 || z < 0 || x >= w || z >= d || !active[x + z * w]) {
                    continue;
                }
                double k = Math.max(0, RADIUS - Math.hypot(x - ci, z - cj));
                weights += k;
                brush[a + RADIUS][b + RADIUS] = k;
            }
        }
        if (weights <= 0) {
            return 0;
        }
        for (int a = -RADIUS; a <= RADIUS + 1; a++) {
            for (int b = -RADIUS; b <= RADIUS + 1; b++) {
                int x = i + a;
                int z = j + b;
                if (x < 0 || z < 0 || x >= w || z >= d || !active[x + z * w]) {
                    continue;
                }
                double k = brush[a + RADIUS][b + RADIUS];
                if (k <= 0) {
                    continue;
                }
                double take = amount * k / weights;
                heights[x + z * w] -= take;
                total += take;
            }
        }
        return total;
    }

    /** Loose ground: it slides down past one block of drop per block. Anything else holds up to two. */
    private static final Set<Material> LOOSE = Set.of(Material.SAND, Material.RED_SAND, Material.GRAVEL, Material.DIRT,
            Material.COARSE_DIRT, Material.GRASS_BLOCK, Material.PODZOL, Material.MYCELIUM, Material.ROOTED_DIRT,
            Material.MUD, Material.SNOW_BLOCK, Material.POWDER_SNOW, Material.SOUL_SAND, Material.SOUL_SOIL,
            Material.CLAY, Material.SUSPICIOUS_SAND, Material.SUSPICIOUS_GRAVEL);
    private static final int[][] AROUND = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /**
     * Thermal erosion: slopes steeper than their ground can hold collapse until they rest, and the
     * fallen material piles up at their foot as scree.
     *
     * @param deposit what fills where material piles up, or {@code null} to reuse the terrain
     */
    public static Engine.Compute thermal(Box box, int passes, Pattern deposit) {
        return context -> {
            BlockView view = context.terrain();
            int w = box.width();
            int d = box.depth();
            int[] original = Hydrology.heights(view, box);
            double[] heights = new double[w * d];
            double[] talus = new double[w * d];
            boolean[] active = new boolean[w * d];
            for (int c = 0; c < w * d; c++) {
                active[c] = original[c] != Terrain.NONE;
                heights[c] = active[c] ? original[c] : box.minY();
                talus[c] = active[c] && LOOSE.contains(view.type(box.minX() + c % w, original[c], box.minZ() + c / w)) ? 1 : 2;
            }
            context.progress().phase("simulating", passes);
            for (int pass = 0; pass < passes; pass++) {
                context.progress().tick(1);
                slide(heights, talus, active, w, d);
            }
            ChangeSet changes = context.changes();
            for (int c = 0; c < w * d; c++) {
                int h = original[c];
                if (h == Terrain.NONE) {
                    continue;
                }
                int target = Math.max(box.minY(), Math.min(box.maxY(), (int) Math.round(heights[c])));
                Terrain.reshape(changes, view, box.minX() + c % w, box.minZ() + c / w, h, target,
                        target > h ? deposit : null, context.air());
            }
            return changes;
        };
    }

    /**
     * One pass of thermal erosion: each column gives half of what it holds above the steepest
     * slope it may keep, to its lower neighbours in proportion to how much each is past that slope.
     *
     * @param talus drop each column holds per block of distance
     */
    public static void slide(double[] heights, double[] talus, boolean[] active, int w, int d) {
        double[] delta = new double[w * d];
        double[] excess = new double[AROUND.length];
        for (int j = 0; j < d; j++) {
            for (int i = 0; i < w; i++) {
                int c = i + j * w;
                if (!active[c]) {
                    continue;
                }
                double total = 0;
                double most = 0;
                for (int k = 0; k < AROUND.length; k++) {
                    excess[k] = 0;
                    int a = i + AROUND[k][0];
                    int b = j + AROUND[k][1];
                    if (a < 0 || b < 0 || a >= w || b >= d || !active[a + b * w]) {
                        continue;
                    }
                    double over = heights[c] - heights[a + b * w] - talus[c] * (k < 4 ? 1 : Math.sqrt(2));
                    if (over > 0) {
                        excess[k] = over;
                        total += over;
                        most = Math.max(most, over);
                    }
                }
                if (total <= 0) {
                    continue;
                }
                double moved = most / 2;
                delta[c] -= moved;
                for (int k = 0; k < AROUND.length; k++) {
                    if (excess[k] > 0) {
                        delta[i + AROUND[k][0] + (j + AROUND[k][1]) * w] += moved * excess[k] / total;
                    }
                }
            }
        }
        for (int c = 0; c < w * d; c++) {
            heights[c] += delta[c];
        }
    }

    private static double[][] brush() {
        return new double[RADIUS * 2 + 2][RADIUS * 2 + 2];
    }
}
