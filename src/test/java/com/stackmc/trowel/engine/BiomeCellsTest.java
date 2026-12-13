package com.stackmc.trowel.engine;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.geom.Region;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BiomeCellsTest {

    @Test
    @DisplayName("//setbiome on a sphere skips the cells in the corners of its box")
    void sphereSkipsCorners() {
        Box box = new Box(0, 0, 0, 31, 31, 31);
        Region sphere = Region.ellipsoid(box);
        assertTrue(Engine.touches(sphere, box, 12, 12, 12));
        assertFalse(Engine.touches(sphere, box, 0, 0, 0));
        assertFalse(Engine.touches(sphere, box, 28, 28, 28));
        assertFalse(Engine.touches(sphere, box, 0, 28, 28));
    }

    @Test
    @DisplayName("//setbiome on a cylinder keeps every height of the cells it covers")
    void cylinderKeepsHeight() {
        Box box = new Box(0, 0, 0, 31, 63, 31);
        Region cylinder = Region.cylinder(box);
        assertTrue(Engine.touches(cylinder, box, 12, 0, 12));
        assertTrue(Engine.touches(cylinder, box, 12, 60, 12));
        assertFalse(Engine.touches(cylinder, box, 0, 32, 0));
    }
}
