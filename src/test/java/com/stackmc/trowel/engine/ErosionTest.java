package com.stackmc.trowel.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErosionTest {

    private static final int W = 48;

    /** A cone 16 blocks high and 16 wide in the middle of a flat 48 x 48 map. */
    private static double[] cone() {
        double[] h = new double[W * W];
        for (int i = 0; i < W; i++) {
            for (int j = 0; j < W; j++) {
                h[i + j * W] = Math.max(0, 16 - Math.hypot(i - 23.5, j - 23.5));
            }
        }
        return h;
    }

    private static boolean[] all() {
        boolean[] active = new boolean[W * W];
        Arrays.fill(active, true);
        return active;
    }

    @Test
    @DisplayName("Drops take from the slopes and leave all their sediment lower down, without moving the heights wildly")
    void digsSlopesAndDepositsBelow() {
        double[] before = cone();
        double[] after = before.clone();
        Erosion.simulate(after, all(), W, W, W * W * 5, new SplittableRandom(7), null);

        double dug = 0;
        double filled = 0;
        double worst = 0;
        for (int c = 0; c < after.length; c++) {
            double delta = after[c] - before[c];
            if (delta < 0) {
                dug -= delta;
            } else {
                filled += delta;
            }
            worst = Math.max(worst, Math.abs(delta));
        }
        assertTrue(dug > 50, "the slopes are dug: " + dug);
        assertTrue(filled > 10, "sediment is left: " + filled + " dug " + dug);
        assertEquals(dug, filled, dug * 1e-9, "what is dug is left somewhere on the map");
        assertTrue(worst < 8, "no column moves more than half the cone: " + worst);
        assertTrue(after[23 + 23 * W] > 10, "the summit stays a summit");
    }

    @Test
    @DisplayName("Erosion carves gullies: the slope ring becomes uneven")
    void carvesGullies() {
        double[] after = cone();
        Erosion.simulate(after, all(), W, W, W * W * 5, new SplittableRandom(3), null);
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (int a = 0; a < 360; a += 3) {
            double r = Math.toRadians(a);
            int i = (int) Math.round(23.5 + 8 * Math.cos(r));
            int j = (int) Math.round(23.5 + 8 * Math.sin(r));
            min = Math.min(min, after[i + j * W]);
            max = Math.max(max, after[i + j * W]);
        }
        assertTrue(max - min > 1, "heights around the ring differ by more than a block: " + (max - min));
    }

    @Test
    @DisplayName("Inactive columns are never changed, and the same seed gives the same relief")
    void inactiveColumnsAndSeed() {
        boolean[] active = all();
        for (int j = 0; j < W; j++) {
            active[20 + j * W] = false;
        }
        double[] a = cone();
        double[] b = cone();
        Erosion.simulate(a, active, W, W, W * W * 3, new SplittableRandom(11), null);
        Erosion.simulate(b, active, W, W, W * W * 3, new SplittableRandom(11), null);
        assertArrayEquals(a, b);
        double[] start = cone();
        for (int j = 0; j < W; j++) {
            assertEquals(start[20 + j * W], a[20 + j * W]);
        }
    }

    @Test
    @DisplayName("A flat map stays flat")
    void flatStaysFlat() {
        double[] h = new double[W * W];
        Arrays.fill(h, 10);
        Erosion.simulate(h, all(), W, W, W * W * 2, new SplittableRandom(1), null);
        for (double v : h) {
            assertEquals(10, v, 0.5);
        }
    }
}
