package com.stackmc.trowel.ui;

import com.stackmc.trowel.Session;
import com.stackmc.trowel.api.Box;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CuiTest {

    @Test
    void cuboid() {
        Box box = new Box(0, 60, 0, 9, 64, 4);
        assertEquals(List.of("s|cuboid", "p|0|0|60|0|250", "p|1|9|64|4|250"),
                Cui.messages(box, new int[]{0, 60, 0}, new int[]{9, 64, 4}, Session.Shape.CUBOID, null));
        assertEquals(List.of("s|cuboid", "p|0|1|2|3|-1"),
                Cui.messages(null, new int[]{1, 2, 3}, null, Session.Shape.CUBOID, null));
    }

    @Test
    void shapes() {
        Box box = new Box(0, 10, 0, 10, 20, 6);
        assertEquals(List.of("s|cylinder", "cyl|5|10|3|5.0|3.0", "mm|10|20"),
                Cui.messages(box, null, null, Session.Shape.CYLINDER, null));
        assertEquals(List.of("s|ellipsoid", "e|0|5|15|3", "e|1|5|5|3"),
                Cui.messages(box, null, null, Session.Shape.SPHERE, null));
        assertEquals(List.of("s|polygon2d", "p2|0|0|0|" + box.volume(), "p2|1|10|6|" + box.volume(), "mm|10|20"),
                Cui.messages(box, null, null, Session.Shape.CUBOID, new int[][]{{0, 0}, {10, 6}}));
    }
}
