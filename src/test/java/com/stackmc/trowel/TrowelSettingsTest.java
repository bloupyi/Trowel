package com.stackmc.trowel;

import org.bukkit.Material;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TrowelSettingsTest {

    private static final TrowelSettings SETTINGS = new TrowelSettings(50_000, 8_192, 25, 15, 1_024, 5_000_000, 16_384,
            5_000_000, 50_000_000,
            160, 64, 30, Material.WOODEN_AXE, true, List.of("axiom.default"), 10, "warn", 0, "", 200,
            0, true, true, 30, 48, 10);

    private static Permissible with(Map<String, Boolean> permissions) {
        Permissible[] self = new Permissible[1];
        self[0] = (Permissible) Proxy.newProxyInstance(Permissible.class.getClassLoader(),
                new Class<?>[] {Permissible.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> Boolean.TRUE.equals(permissions.get((String) args[0]));
                    case "getEffectivePermissions" -> permissions.entrySet().stream()
                            .map(e -> new PermissionAttachmentInfo(self[0], e.getKey(), null, e.getValue()))
                            .collect(Collectors.toSet());
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return self[0];
    }

    @Test
    @DisplayName("Without a limit permission, the config limits apply")
    void defaults() {
        Permissible who = with(Map.of("trowel.use", true));
        assertEquals(50_000, SETTINGS.maxBlocks(who));
        assertEquals(1_024, SETTINGS.maxChunks(who));
    }

    @Test
    @DisplayName("The highest trowel.limit.<n> granted wins, even below the default")
    void highestGranted() {
        assertEquals(200_000, SETTINGS.maxBlocks(with(Map.of("trowel.limit.200000", true, "trowel.limit.100000", true))));
        assertEquals(10_000, SETTINGS.maxBlocks(with(Map.of("trowel.limit.10000", true))));
        assertEquals(50_000, SETTINGS.maxBlocks(with(Map.of("trowel.limit.200000", false))));
        assertEquals(4_096, SETTINGS.maxChunks(with(Map.of("trowel.limit.chunks.4096", true, "trowel.limit.200000", true))));
        assertEquals(50_000, SETTINGS.maxBlocks(with(Map.of("trowel.limit.chunks.4096", true))));
    }

    @Test
    @DisplayName("No permission, bypass included, goes past the hard caps")
    void hardCap() {
        assertEquals(5_000_000, SETTINGS.maxBlocks(with(Map.of("trowel.limit.999999999999", true))));
        assertEquals(16_384, SETTINGS.maxChunks(with(Map.of("trowel.limit.chunks.100000", true))));
        Permissible bypass = with(Map.of("trowel.bypass.limit", true));
        assertEquals(5_000_000, SETTINGS.maxBlocks(bypass));
        assertEquals(16_384, SETTINGS.maxChunks(bypass));
        assertEquals(50_000_000, SETTINGS.maxCopyBlocks(bypass));
    }

    @Test
    @DisplayName("Copies have their own limit, apart from the block limit")
    void copyLimit() {
        assertEquals(5_000_000, SETTINGS.maxCopyBlocks(with(Map.of("trowel.limit.10000", true))));
        assertEquals(20_000_000, SETTINGS.maxCopyBlocks(with(Map.of("trowel.limit.copy.20000000", true))));
        assertEquals(50_000_000, SETTINGS.maxCopyBlocks(with(Map.of("trowel.limit.copy.999999999", true))));
        assertEquals(50_000, SETTINGS.maxBlocks(with(Map.of("trowel.limit.copy.20000000", true))));
    }

    @Test
    @DisplayName("Malformed numbers are ignored")
    void malformed() {
        assertEquals(-1, TrowelSettings.granted("trowel.limit.", true, TrowelSettings.BLOCK_LIMIT));
        assertEquals(-1, TrowelSettings.granted("trowel.limit.12k", true, TrowelSettings.BLOCK_LIMIT));
        assertEquals(-1, TrowelSettings.granted("trowel.limit.9999999999999999999", true, TrowelSettings.BLOCK_LIMIT));
    }
}
