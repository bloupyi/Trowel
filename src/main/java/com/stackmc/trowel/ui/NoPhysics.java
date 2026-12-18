package com.stackmc.trowel.ui;

import com.stackmc.trowel.Session;
import com.stackmc.trowel.Trowel;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * //physics off: blocks placed or broken by hand do not update their neighbours.
 *
 * <p>The updates whose source is such a block are cancelled during the tick it changed, and a
 * gravity block placed that way never starts falling, until it is broken or replaced. Those
 * positions are kept in the chunk's persistent data, so they survive restarts and world reloads.</p>
 */
public final class NoPhysics implements Listener {

    private final Trowel trowel;
    /** Changed this tick by a player without physics. */
    private final Set<Location> quiet = new HashSet<>();
    /** Positions in a chunk placed by a player without physics: they do not fall. */
    private static final NamespacedKey FROZEN = new NamespacedKey("trowel", "frozen");

    public NoPhysics(Trowel trowel) {
        this.trowel = trowel;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (!off(event.getPlayer())) {
            setFrozen(block, false);
            return;
        }
        setFrozen(block, true);
        quiet(block.getLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        setFrozen(event.getBlock(), false);
        if (off(event.getPlayer())) {
            quiet(event.getBlock().getLocation());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPhysics(BlockPhysicsEvent event) {
        if (!quiet.isEmpty() && quiet.contains(event.getSourceBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onFall(EntityChangeBlockEvent event) {
        Block block = event.getBlock();
        // Also fired on landing: only the block starting to fall still has its own type in the world.
        if (event.getEntity() instanceof FallingBlock falling
                && block.getType() == falling.getBlockData().getMaterial() && isFrozen(block)) {
            event.setCancelled(true);
        }
    }

    private boolean off(Player player) {
        Session session = trowel.existingSession(player);
        // Like //noclip: only where the player may build.
        return session != null && session.isNoPhysics() && trowel.host().denyEdit(player) == null;
    }

    private void quiet(Location at) {
        if (quiet.isEmpty()) {
            Bukkit.getScheduler().runTask(trowel.plugin(), quiet::clear);
        }
        quiet.add(at);
    }

    private static long pack(Block block) {
        return (long) block.getY() << 8 | (block.getX() & 15) << 4 | block.getZ() & 15;
    }

    private static boolean isFrozen(Block block) {
        long[] frozen = block.getChunk().getPersistentDataContainer().get(FROZEN, PersistentDataType.LONG_ARRAY);
        if (frozen == null) {
            return false;
        }
        long at = pack(block);
        for (long position : frozen) {
            if (position == at) {
                return true;
            }
        }
        return false;
    }

    private static void setFrozen(Block block, boolean frozen) {
        Chunk chunk = block.getChunk();
        PersistentDataContainer data = chunk.getPersistentDataContainer();
        long[] positions = data.getOrDefault(FROZEN, PersistentDataType.LONG_ARRAY, new long[0]);
        long at = pack(block);
        int index = -1;
        for (int i = 0; i < positions.length; i++) {
            if (positions[i] == at) {
                index = i;
                break;
            }
        }
        if (frozen == (index >= 0)) {
            return;
        }
        if (frozen) {
            positions = Arrays.copyOf(positions, positions.length + 1);
            positions[positions.length - 1] = at;
        } else {
            positions[index] = positions[positions.length - 1];
            positions = Arrays.copyOf(positions, positions.length - 1);
        }
        if (positions.length == 0) {
            data.remove(FROZEN);
        } else {
            data.set(FROZEN, PersistentDataType.LONG_ARRAY, positions);
        }
    }
}
