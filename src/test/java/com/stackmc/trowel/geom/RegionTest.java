package com.stackmc.trowel.geom;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.api.Keys;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionTest {

    private static long brute(Region region, Box box) {
        long count = 0;
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int y = box.minY(); y <= box.maxY(); y++) {
                for (int z = box.minZ(); z <= box.maxZ(); z++) {
                    if (region.contains(x, y, z)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    @Test
    @DisplayName("The sphere inscribed in a cube is the one //sphere draws")
    void sphereMatchesShapes() {
        Box box = Box.around(10, 64, -3, 4);
        Region sphere = Region.ellipsoid(box);
        LongOpenHashSet drawn = new LongOpenHashSet();
        Shapes.ellipsoid(10, 64, -3, 4, 4, 4, false, (x, y, z) -> drawn.add(Keys.pack(x, y, z)));
        assertEquals(drawn.size(), sphere.volume(box));
        assertEquals(drawn.size(), brute(sphere, box));
        drawn.forEach((long key) -> assertTrue(sphere.contains(Keys.x(key), Keys.y(key), Keys.z(key))));
    }

    @Test
    @DisplayName("The cylinder inscribed in a box is the one //cyl draws, over the box height")
    void cylinderMatchesShapes() {
        Box box = new Box(-5, 0, -5, 5, 6, 5);
        Region cylinder = Region.cylinder(box);
        LongOpenHashSet drawn = new LongOpenHashSet();
        Shapes.cylinder(0, 0, 0, 5, 5, 7, false, (x, y, z) -> drawn.add(Keys.pack(x, y, z)));
        assertEquals(drawn.size(), cylinder.volume(box));
        assertEquals(drawn.size(), brute(cylinder, box));
        assertTrue(cylinder.contains(5, 3, 0));
        assertFalse(cylinder.contains(5, 3, 5));
    }

    @Test
    @DisplayName("A one block box is a one block sphere and cylinder")
    void tiny() {
        Box box = new Box(3, 3, 3, 3, 3, 3);
        assertEquals(1, Region.ellipsoid(box).volume(box));
        assertEquals(1, Region.cylinder(box).volume(box));
    }

    @Test
    @DisplayName("A polygon prism counts its columns times the height")
    void prism() {
        Polygon polygon = new Polygon(new int[]{0, 4, 4, 0}, new int[]{0, 0, 4, 4});
        Box box = new Box(0, 10, 0, 4, 12, 4);
        Region prism = Region.prism(polygon, box);
        assertEquals(75, prism.volume(box));
        assertEquals(75, brute(prism, box));
    }

    @Test
    @DisplayName("The hull of a cube's corners is the whole cube")
    void hullCube() {
        int[][] corners = new int[8][];
        for (int i = 0; i < 8; i++) {
            corners[i] = new int[]{(i & 1) * 4, (i >> 1 & 1) * 4, (i >> 2 & 1) * 4};
        }
        ConvexHull hull = new ConvexHull(corners);
        Box box = new Box(0, 0, 0, 4, 4, 4);
        assertEquals(125, hull.volume(box));
        assertEquals(125, brute(hull, box));
    }

    @Test
    @DisplayName("The hull of a tetrahedron cuts the corner off the cube, and keeps its points")
    void hullTetrahedron() {
        int[][] points = {{0, 0, 0}, {6, 0, 0}, {0, 6, 0}, {0, 0, 6}};
        ConvexHull hull = new ConvexHull(points);
        for (int[] p : points) {
            assertTrue(hull.contains(p[0], p[1], p[2]));
        }
        assertTrue(hull.contains(1, 1, 1));
        assertTrue(hull.contains(2, 2, 2));
        assertFalse(hull.contains(3, 3, 3));
        assertFalse(hull.contains(6, 6, 6));
        Box box = new Box(0, 0, 0, 6, 6, 6);
        assertEquals(brute(hull, box), hull.volume(box));
    }

    @Test
    @DisplayName("Flat and straight hulls stay solid, one block thick")
    void hullDegenerate() {
        ConvexHull one = new ConvexHull(new int[][]{{5, 70, 5}});
        assertEquals(1, one.volume(new Box(4, 69, 4, 6, 71, 6)));

        ConvexHull line = new ConvexHull(new int[][]{{0, 0, 0}, {8, 0, 0}});
        assertEquals(9, line.volume(new Box(-1, -1, -1, 9, 1, 1)));

        // A tilted triangle: every column under it has a block, none has a gap.
        ConvexHull tilted = new ConvexHull(new int[][]{{0, 0, 0}, {10, 5, 0}, {0, 0, 10}});
        for (int x = 0; x <= 10; x++) {
            for (int z = 0; z + x <= 10; z++) {
                assertTrue(tilted.low(x, z) <= tilted.high(x, z), x + " " + z);
            }
        }
        assertFalse(tilted.contains(10, 5, 10));
    }

    @Test
    @DisplayName("A hull far from the origin does not overflow")
    void hullFar() {
        ConvexHull hull = new ConvexHull(new int[][]{{29_000_000, 0, 29_000_000}, {29_000_004, 4, 29_000_004},
                {29_000_000, 4, 29_000_004}, {29_000_004, 0, 29_000_000}});
        assertTrue(hull.contains(29_000_002, 2, 29_000_002));
        assertFalse(hull.contains(29_000_004, 0, 29_000_004));
    }
}
