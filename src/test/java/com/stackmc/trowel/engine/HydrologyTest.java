package com.stackmc.trowel.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HydrologyTest {

    private static boolean[] all(int n) {
        boolean[] active = new boolean[n];
        Arrays.fill(active, true);
        return active;
    }

    @Test
    @DisplayName("A valley sloping to the south drains into its bottom line, the most at its outlet")
    void valleyDrainsToItsOutlet() {
        int w = 21;
        int d = 30;
        int[] h = new int[w * d];
        for (int j = 0; j < d; j++) {
            for (int i = 0; i < w; i++) {
                h[i + j * w] = 100 + Math.abs(i - 10) * 2 + (d - j) / 3;
            }
        }
        Hydrology.Flow flow = Hydrology.flow(h, all(w * d), w, d);
        int outlet = 10 + (d - 1) * w;
        int most = 0;
        for (int a : flow.accumulation()) {
            most = Math.max(most, a);
        }
        assertEquals(most, flow.accumulation()[outlet], "the outlet gathers the most");
        assertTrue(flow.accumulation()[outlet] > w * d / 3, "a good part of the valley: " + flow.accumulation()[outlet]);
        assertTrue(flow.accumulation()[10 + 15 * w] > flow.accumulation()[3 + 15 * w] * 5, "the bottom line carries more than the sides");
        assertTrue(Arrays.equals(h, flow.filled()), "no hollow, nothing fills");
    }

    @Test
    @DisplayName("A bowl fills into a lake up to its rim; a one-block pit stays dry")
    void bowlBecomesLake() {
        int w = 20;
        int[] h = new int[w * w];
        Arrays.fill(h, 70);
        for (int j = 5; j < 15; j++) {
            for (int i = 5; i < 15; i++) {
                h[i + j * w] = 64;
            }
        }
        h[2 + 2 * w] = 68;
        Hydrology.Flow flow = Hydrology.flow(h, all(w * w), w, w);
        boolean[] lake = Hydrology.lakes(h, flow.filled(), w, w);
        assertEquals(70, flow.filled()[10 + 10 * w]);
        assertTrue(lake[10 + 10 * w]);
        assertEquals(70, flow.filled()[2 + 2 * w]);
        assertFalse(lake[2 + 2 * w], "a single pit is too small for a lake");
        assertFalse(lake[0]);
    }

    @Test
    @DisplayName("Moisture: wet in the valley bottom, near water and low; dry on the crest")
    void moisture() {
        int w = 21;
        int d = 21;
        int[] h = new int[w * d];
        for (int j = 0; j < d; j++) {
            for (int i = 0; i < w; i++) {
                h[i + j * w] = 80 - Math.abs(i - 10) - (j / 2);
            }
        }
        boolean[] near = new boolean[w * d];
        double[] wet = Hydrology.moisture(h, all(w * d), near, w, d);
        assertTrue(wet[0 + 20 * w] > wet[10 + 0 * w], "low edge wetter than the top of the crest");
        near[10] = true;
        double[] wetter = Hydrology.moisture(h, all(w * d), near, w, d);
        assertTrue(wetter[10] > wet[10]);
        for (double v : wet) {
            assertTrue(v >= 0 && v <= 1);
        }
    }

    @Test
    @DisplayName("Thermal erosion: a cliff relaxes to the slope its ground holds, without losing material")
    void thermalRelaxesCliff() {
        int w = 30;
        int d = 3;
        double[] h = new double[w * d];
        double[] talus = new double[w * d];
        for (int j = 0; j < d; j++) {
            for (int i = 0; i < w; i++) {
                h[i + j * w] = i < 15 ? 40 : 10;
            }
        }
        Arrays.fill(talus, 1);
        double before = Arrays.stream(h).sum();
        for (int pass = 0; pass < 400; pass++) {
            Erosion.slide(h, talus, all(w * d), w, d);
        }
        assertEquals(before, Arrays.stream(h).sum(), 1e-6);
        for (int i = 1; i < w; i++) {
            double drop = h[i - 1 + w] - h[i + w];
            assertTrue(drop <= 1.2, "slope at " + i + ": " + drop);
        }
        assertTrue(h[20 + w] > 10.5, "scree piled at the foot");

        double[] rock = new double[w * d];
        for (int c = 0; c < w * d; c++) {
            rock[c] = (c % w) < 15 ? 40 : 10;
        }
        double[] steep = new double[w * d];
        Arrays.fill(steep, 2);
        for (int pass = 0; pass < 400; pass++) {
            Erosion.slide(rock, steep, all(w * d), w, d);
        }
        assertTrue(rock[14 + w] - rock[15 + w] > 1.5, "rock holds a steeper slope than loose ground");
    }

    @Test
    @DisplayName("Snow drifts: deep behind a wall, one layer on flat ground, none on a crest facing the wind")
    void snowDrifts() {
        int w = 20;
        int[] h = new int[w];
        Arrays.fill(h, 64);
        h[5] = 68;
        // Wind blows to +x (east): upwind is -x.
        assertEquals(1, Generators.driftLayers(h, w, 1, 15, 0, -1, 0, 1));
        assertTrue(Generators.driftLayers(h, w, 1, 6, 0, -1, 0, 1) >= 8, "deep just behind the wall");
        assertTrue(Generators.driftLayers(h, w, 1, 6, 0, -1, 0, 1) > Generators.driftLayers(h, w, 1, 9, 0, -1, 0, 1),
                "thinner further from the wall");
        assertEquals(0, Generators.driftLayers(h, w, 1, 5, 0, -1, 0, 1), "the wall top faces the wind");
        assertTrue(Generators.driftLayers(h, w, 1, 4, 0, 1, 0, 1) >= 8, "wind the other way: the other side drifts");
    }
}
