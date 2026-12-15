package com.stackmc.trowel.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlacementBudgetTest {

    @Test
    @DisplayName("The placing budget is whole on a healthy server and shrinks as ticks get longer")
    void budgetFollowsTheServer() {
        assertEquals(8192, Engine.budget(8192, 12, 30, 48, 10));
        assertEquals(8192, Engine.budget(8192, 30, 30, 48, 10));
        int busy = Engine.budget(8192, 39, 30, 48, 10);
        assertTrue(busy < 8192 && busy > 819, "39 ms: " + busy);
        assertEquals(819, Engine.budget(8192, 48, 30, 48, 10));
        assertEquals(819, Engine.budget(8192, 200, 30, 48, 10));
        assertEquals(256, Engine.budget(1000, 60, 30, 48, 10));
        assertEquals(100, Engine.budget(100, 60, 30, 48, 10));
        assertEquals(4096, Engine.budget(8192, 60, 40, 60, 50));
        assertEquals(8192, Engine.budget(8192, 45, 50, 60, 50));
    }
}
