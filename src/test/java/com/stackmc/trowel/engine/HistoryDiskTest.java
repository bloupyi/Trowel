package com.stackmc.trowel.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class HistoryDiskTest {

    @Test
    void roundTrip(@TempDir File dir) throws Exception {
        UUID world = UUID.randomUUID();
        java.util.Map<String, String> sign = new java.util.LinkedHashMap<>();
        sign.put("text", "hi");
        java.util.Map<Long, Map<String, String>> params = new java.util.LinkedHashMap<>();
        params.put(7L, sign);
        params.put(8L, null);
        EntityCopy copy = new EntityCopy(1.5, 2, 3, 90, 10, new int[]{1, 0, 0, 0, 1, 0, 0, 0, 1}, new byte[]{4, 5});
        HistoryDisk.Encoded e = new HistoryDisk.Encoded(world, "brush:1:sphere", "Sphere", 1234L,
                Map.of(1L, "minecraft:stone", 2L, "minecraft:air"), Map.of(1L, "minecraft:dirt", 2L, "minecraft:stone"),
                params, Map.of(), Map.of(3L, new byte[]{9, 8, 7}), Map.of(),
                List.of(new EntityCopy.Live(UUID.randomUUID(), copy)), List.of(),
                Map.of(64L, "minecraft:plains"), Map.of(64L, "minecraft:desert"));
        File file = new File(dir, "a/1.bin");
        HistoryDisk.write(file, e);
        HistoryDisk.Encoded r = HistoryDisk.read(file);
        assertEquals(world, r.world());
        assertEquals("brush:1:sphere", r.stroke());
        assertEquals("Sphere", r.label());
        assertEquals(1234L, r.createdAt());
        assertEquals(e.before(), r.before());
        assertEquals(e.after(), r.after());
        assertEquals(sign, r.paramsBefore().get(7L));
        assertNull(r.paramsBefore().get(8L));
        assertArrayEquals(new byte[]{9, 8, 7}, r.tilesBefore().get(3L));
        EntityCopy back = r.added().getFirst().copy();
        assertEquals(1.5, back.x());
        assertArrayEquals(new byte[]{4, 5}, back.data());
        assertEquals("minecraft:desert", r.biomesAfter().get(64L));
    }
}
