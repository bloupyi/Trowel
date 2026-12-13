package com.stackmc.trowel.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QueueTest {

    @Test
    void placeInLine() {
        assertEquals("waiting (1st in line)", Engine.inLine(1));
        assertEquals("waiting (2nd in line)", Engine.inLine(2));
        assertEquals("waiting (3rd in line)", Engine.inLine(3));
        assertEquals("waiting (4th in line)", Engine.inLine(4));
        assertEquals("waiting (11th in line)", Engine.inLine(11));
        assertEquals("waiting (12th in line)", Engine.inLine(12));
        assertEquals("waiting (21st in line)", Engine.inLine(21));
        assertEquals("waiting (112th in line)", Engine.inLine(112));
    }
}
