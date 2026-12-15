package com.stackmc.trowel.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlacementBudgetTest {

    @Test
    @DisplayName("The placing budget is whole on a healthy server and shrinks as ticks get longer")
    void budgetFollowsTheServer() {
        assertEquals(8192, Engine.budget(8192, 12));
        assertEquals(8192, Engine.budget(8192, 30));
        int busy = Engine.budget(8192, 39);
        assertTrue(busy < 8192 && busy > 819, "39 ms: " + busy);
        assertEquals(819, Engine.budget(8192, 48));
        assertEquals(819, Engine.budget(8192, 200));
        assertEquals(256, Engine.budget(1000, 60));
        assertEquals(100, Engine.budget(100, 60));
    }
}
