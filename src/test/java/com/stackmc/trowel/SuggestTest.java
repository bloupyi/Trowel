package com.stackmc.trowel;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SuggestTest {

    @Test
    void typosFindTheirWord() {
        List<String> words = List.of("set", "replace", "stone", "stone_bricks", "spruce_log", "smooth3d");
        assertEquals("stone", Suggest.closest("stonne", words));
        assertEquals("replace", Suggest.closest("replcae", words));
        assertEquals("spruce_log", Suggest.closest("sprcue_log", words));
        assertEquals("set", Suggest.closest("sett", words));
        assertNull(Suggest.closest("xyzzy", words));
        assertEquals("", Suggest.hint("banana", words));
    }
}
