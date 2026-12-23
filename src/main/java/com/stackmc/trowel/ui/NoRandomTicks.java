package com.stackmc.trowel.ui;

import org.bukkit.Bukkit;
import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldLoadEvent;

/** Random ticks grow, dry out and break plants placed by builders: every world gets randomTickSpeed 0. */
public final class NoRandomTicks implements Listener {

    public NoRandomTicks() {
        Bukkit.getWorlds().forEach(NoRandomTicks::apply);
    }

    @EventHandler
    public void onLoad(WorldLoadEvent event) {
        apply(event.getWorld());
    }

    private static void apply(World world) {
        world.setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
    }
}
