package com.stackmc.trowel.engine;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.pattern.Palette;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;

import java.util.PriorityQueue;
import java.util.SplittableRandom;

/**
 * Where water goes on the relief of the selection: which hollows fill into lakes, and how many
 * columns drain through each column (rivers form where many do).
 *
 * <p>Priority flood (Barnes, 2014) from the edges of the selection: each column drains to the one
 * the flood reached it from, so water crosses flats and lakes without getting stuck.</p>
 */
public final class Hydrology {

    private static final int[][] AROUND = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    /** Smaller hollows are not worth a lake: puddles everywhere would spoil the relief. */
    static final int MIN_LAKE = 9;

    private Hydrology() {
    }

    /**
     * @param filled       height of the water surface once hollows are full (the height itself elsewhere)
     * @param accumulation columns that drain through each column, itself included (0 when inactive)
     */
    public record Flow(int[] filled, int[] accumulation) {
    }

    /** Heights {@code h[i + j * w]}; inactive columns are holes the water leaves through. */
    public static Flow flow(int[] h, boolean[] active, int w, int d) {
        int n = w * d;
        int[] filled = h.clone();
        int[] parent = new int[n];
        int[] order = new int[n];
        int count = 0;
        boolean[] seen = new boolean[n];
        // Lowest first, then first come first served: long = height << 32 | arrival.
        PriorityQueue<long[]> queue = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
        long arrival = 0;
        for (int j = 0; j < d; j++) {
            for (int i = 0; i < w; i++) {
                int c = i + j * w;
                if (active[c] && edge(active, w, d, i, j)) {
                    seen[c] = true;
                    parent[c] = -1;
                    queue.add(new long[]{filled[c], arrival++, c});
                }
            }
        }
        while (!queue.isEmpty()) {
            int c = (int) queue.poll()[2];
            order[count++] = c;
            int ci = c % w;
            int cj = c / w;
            for (int[] o : AROUND) {
                int i = ci + o[0];
                int j = cj + o[1];
                if (i < 0 || j < 0 || i >= w || j >= d) {
                    continue;
                }
                int m = i + j * w;
                if (seen[m] || !active[m]) {
                    continue;
                }
                seen[m] = true;
                filled[m] = Math.max(h[m], filled[c]);
                parent[m] = c;
                queue.add(new long[]{filled[m], arrival++, m});
            }
        }
        int[] accumulation = new int[n];
        for (int k = 0; k < count; k++) {
            accumulation[order[k]] = 1;
        }
        for (int k = count - 1; k >= 0; k--) {
            int c = order[k];
            if (parent[c] >= 0) {
                accumulation[parent[c]] += accumulation[c];
            }
        }
        return new Flow(filled, accumulation);
    }

    private static boolean edge(boolean[] active, int w, int d, int i, int j) {
        if (i == 0 || j == 0 || i == w - 1 || j == d - 1) {
            return true;
        }
        for (int[] o : AROUND) {
            if (!active[i + o[0] + (j + o[1]) * w]) {
                return true;
            }
        }
        return false;
    }

    /** Lake columns: under water once hollows fill, in hollows of at least {@link #MIN_LAKE} columns. */
    public static boolean[] lakes(int[] h, int[] filled, int w, int d) {
        boolean[] lake = new boolean[w * d];
        boolean[] seen = new boolean[w * d];
        int[] stack = new int[w * d];
        int[] group = new int[w * d];
        for (int s = 0; s < w * d; s++) {
            if (seen[s] || filled[s] <= h[s]) {
                continue;
            }
            int size = 0;
            int top = 0;
            stack[top++] = s;
            seen[s] = true;
            while (top > 0) {
                int c = stack[--top];
                group[size++] = c;
                for (int k = 0; k < 4; k++) {
                    int i = c % w + AROUND[k][0];
                    int j = c / w + AROUND[k][1];
                    if (i < 0 || j < 0 || i >= w || j >= d) {
                        continue;
                    }
                    int m = i + j * w;
                    if (!seen[m] && filled[m] > h[m]) {
                        seen[m] = true;
                        stack[top++] = m;
                    }
                }
            }
            if (size >= MIN_LAKE) {
                for (int k = 0; k < size; k++) {
                    lake[group[k]] = true;
                }
            }
        }
        return lake;
    }

    /** Heights of the selection's columns, {@link Terrain#NONE} where there is no ground. */
    static int[] heights(BlockView view, Box box) {
        int w = box.width();
        int d = box.depth();
        int[] h = new int[w * d];
        for (int i = 0; i < w; i++) {
            for (int j = 0; j < d; j++) {
                h[i + j * w] = Terrain.surface(view, box.minX() + i, box.minZ() + j, box.maxY(), box.minY());
            }
        }
        return h;
    }

    private static boolean[] active(int[] h) {
        boolean[] active = new boolean[h.length];
        for (int c = 0; c < h.length; c++) {
            active[c] = h[c] != Terrain.NONE;
        }
        return active;
    }

    /**
     * Fills the hollows with lakes and digs rivers where at least {@code minArea} columns drain:
     * one block wide, three past 4 times that, five past 16 times.
     */
    public static Engine.Compute rivers(Box box, int minArea) {
        return context -> {
            BlockView view = context.terrain();
            int w = box.width();
            int d = box.depth();
            int[] h = heights(view, box);
            boolean[] active = active(h);
            context.progress().phase("computing", 3);
            Flow flow = flow(h, active, w, d);
            context.progress().tick(1);
            boolean[] lake = lakes(h, flow.filled(), w, d);
            context.progress().tick(1);

            // Water level of each river column: the lowest river centre that reaches it.
            int[] level = new int[w * d];
            java.util.Arrays.fill(level, Integer.MAX_VALUE);
            for (int c = 0; c < w * d; c++) {
                int a = flow.accumulation()[c];
                if (!active[c] || lake[c] || a < minArea) {
                    continue;
                }
                int r = a >= minArea * 16 ? 2 : a >= minArea * 4 ? 1 : 0;
                for (int di = -r; di <= r; di++) {
                    for (int dj = -r; dj <= r; dj++) {
                        int i = c % w + di;
                        int j = c / w + dj;
                        if (i < 0 || j < 0 || i >= w || j >= d || di * di + dj * dj > r * r + r) {
                            continue;
                        }
                        int m = i + j * w;
                        if (active[m] && !lake[m]) {
                            level[m] = Math.min(level[m], Math.min(h[m], h[c]));
                        }
                    }
                }
            }

            ChangeSet changes = context.changes();
            BlockData water = Material.WATER.createBlockData();
            for (int c = 0; c < w * d; c++) {
                int x = box.minX() + c % w;
                int z = box.minZ() + c / w;
                if (lake[c]) {
                    int surface = Math.min(box.maxY(), flow.filled()[c]);
                    for (int y = h[c] + 1; y <= surface; y++) {
                        changes.set(x, y, z, water);
                    }
                } else if (level[c] != Integer.MAX_VALUE) {
                    for (int y = level[c] + 1; y <= h[c] + 1 && y <= box.maxY(); y++) {
                        if (y == h[c] + 1 && view.air(x, y, z)) {
                            continue;
                        }
                        changes.set(x, y, z, context.air());
                    }
                    changes.set(x, level[c], z, water);
                }
            }
            context.progress().tick(1);
            return changes;
        };
    }

    /**
     * How wet each column is, from 0 (dry) to 1 (wet): water draining through it, water nearby,
     * shade (slopes facing south dry out) and height (summits are drier).
     */
    static double[] moisture(int[] h, boolean[] active, boolean[] nearWater, int w, int d) {
        Flow flow = flow(h, active, w, d);
        int max = 1;
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int c = 0; c < w * d; c++) {
            if (active[c]) {
                max = Math.max(max, flow.accumulation()[c]);
                low = Math.min(low, h[c]);
                high = Math.max(high, h[c]);
            }
        }
        double logMax = Math.log(max + 1);
        double[] wet = new double[w * d];
        for (int c = 0; c < w * d; c++) {
            if (!active[c]) {
                continue;
            }
            int j = c / w;
            double m = 0.7 * Math.log(flow.accumulation()[c] + 1) / logMax + (nearWater[c] ? 0.4 : 0);
            // +z is south: a slope going down towards the south faces the sun.
            int north = j > 0 && active[c - w] ? h[c - w] : h[c];
            int south = j < d - 1 && active[c + w] ? h[c + w] : h[c];
            m -= 0.15 * Math.max(0, Math.min(1, (north - south) / 2.0));
            if (high > low) {
                m -= 0.2 * (h[c] - low) / (double) (high - low);
            }
            wet[c] = Math.max(0, Math.min(1, m));
        }
        return wet;
    }

    /**
     * Scatters plants by how wet the ground is: the palette goes from the driest to the wettest.
     * Nothing on cliffs steeper than about 55 degrees.
     */
    public static Engine.Compute ecoScatter(Box box, Palette palette, int density) {
        return context -> {
            BlockView view = context.terrain();
            int w = box.width();
            int d = box.depth();
            int[] h = heights(view, box);
            boolean[] active = active(h);
            boolean[] nearWater = new boolean[w * d];
            context.progress().phase("computing", w);
            for (int c = 0; c < w * d; c++) {
                if (active[c]) {
                    nearWater[c] = water(view, box.minX() + c % w, h[c], box.minZ() + c / w);
                }
            }
            double[] wet = moisture(h, active, nearWater, w, d);
            ChangeSet changes = context.changes();
            SplittableRandom random = new SplittableRandom();
            for (int i = 0; i < w; i++) {
                context.progress().tick(1);
                for (int j = 0; j < d; j++) {
                    int c = i + j * w;
                    int x = box.minX() + i;
                    int z = box.minZ() + j;
                    if (!active[c] || random.nextInt(100) >= density || h[c] + 1 > box.maxY()
                            || !view.air(x, h[c] + 1, z) || Terrain.slope(view, x, h[c], z) > 55) {
                        continue;
                    }
                    changes.set(x, h[c] + 1, z, palette.pick(wet[c]));
                }
            }
            return changes;
        };
    }

    private static boolean water(BlockView view, int x, int y, int z) {
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -2; dy <= 1; dy++) {
                    if (view.type(x + dx, y + dy, z + dz) == Material.WATER) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
