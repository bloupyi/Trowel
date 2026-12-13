package com.stackmc.trowel.engine;

import com.stackmc.trowel.geom.Transform;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class EntityCopyTest {

    private static EntityCopy at(double x, double y, double z) {
        return new EntityCopy(x, y, z, 0, 0, EntityCopy.IDENTITY, new byte[0]);
    }

    @Test
    @DisplayName("An entity turns with the block it stands in")
    void followsBlocks() {
        for (Transform t : Transform.values()) {
            EntityCopy turned = at(2.5, 0.5, -0.5).transformed(t);
            int[] cell = t.apply(2, 0, -1);
            assertEquals(cell[0] + 0.5, turned.x(), 1e-9, t.name());
            assertEquals(cell[1] + 0.5, turned.y(), 1e-9, t.name());
            assertEquals(cell[2] + 0.5, turned.z(), 1e-9, t.name());
        }
    }

    @Test
    @DisplayName("Four quarter turns bring back the position, the look and the wall")
    void fullTurn() {
        EntityCopy e = new EntityCopy(3.2, 1, 0.7, 30, 5, EntityCopy.IDENTITY, new byte[0]);
        EntityCopy turned = e;
        for (int i = 0; i < 4; i++) {
            turned = turned.transformed(Transform.ROTATE_90);
        }
        assertEquals(e.x(), turned.x(), 1e-9);
        assertEquals(e.z(), turned.z(), 1e-9);
        assertEquals(30f, turned.yaw(), 1e-4);
        assertArrayEquals(EntityCopy.IDENTITY, turned.turn());
        assertArrayEquals(new int[]{0, 0, 1}, EntityCopy.apply(e.transformed(Transform.ROTATE_90).turn(), 1, 0, 0));
    }

    @Test
    @DisplayName("A free 90 degree turn matches the quarter turn")
    void freeTurn() {
        EntityCopy a = at(2.25, 0, 0.75).turned(90);
        EntityCopy b = at(2.25, 0, 0.75).transformed(Transform.ROTATE_90);
        assertEquals(b.x(), a.x(), 1e-9);
        assertEquals(b.z(), a.z(), 1e-9);
    }
}
