package com.stackmc.trowel.ui;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImportPermissionTest {

    private static Player player(String... granted) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> method.getName().equals("hasPermission") && args[0] instanceof String node
                        ? java.util.List.of(granted).contains(node) : null);
    }

    @Test
    @DisplayName("Only trowel.library.admin brings schematic files in")
    void adminOnly() {
        IllegalArgumentException denied = assertThrows(IllegalArgumentException.class,
                () -> LibraryCommands.denyImport(player("trowel.use")));
        assertTrue(denied.getMessage().contains("trowel.library.admin"));
        assertDoesNotThrow(() -> LibraryCommands.denyImport(player("trowel.use", "trowel.library.admin")));
    }
}
