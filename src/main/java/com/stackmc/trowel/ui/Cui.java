package com.stackmc.trowel.ui;

import com.stackmc.trowel.Session;
import com.stackmc.trowel.Trowel;
import com.stackmc.trowel.api.Box;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * WorldEditCUI: players whose client has the mod see their Trowel selection drawn by it. The
 * client says hello on {@code worldedit:cui}; from then on the selection is sent each time it
 * changes. Off when WorldEdit or FAWE is installed: they already speak on that channel.
 */
public final class Cui implements PluginMessageListener {

    static final String CHANNEL = "worldedit:cui";

    private final Trowel trowel;
    /** Players with the mod, and the last messages they got. */
    private final Map<UUID, List<String>> clients = new HashMap<>();
    private BukkitTask task;
    private boolean on;

    public Cui(Trowel trowel) {
        this.trowel = trowel;
    }

    public void start() {
        var plugins = Bukkit.getPluginManager();
        if (plugins.getPlugin("WorldEdit") != null || plugins.getPlugin("FastAsyncWorldEdit") != null) {
            trowel.plugin().getLogger().info("WorldEdit is installed: it handles WorldEditCUI, Trowel stays quiet on that channel.");
            return;
        }
        var messenger = Bukkit.getMessenger();
        messenger.registerIncomingPluginChannel(trowel.plugin(), CHANNEL, this);
        messenger.registerOutgoingPluginChannel(trowel.plugin(), CHANNEL);
        task = Bukkit.getScheduler().runTaskTimer(trowel.plugin(), this::tick, 5L, 5L);
        on = true;
    }

    public void stop() {
        if (!on) {
            return;
        }
        if (task != null) {
            task.cancel();
        }
        var messenger = Bukkit.getMessenger();
        messenger.unregisterIncomingPluginChannel(trowel.plugin(), CHANNEL, this);
        messenger.unregisterOutgoingPluginChannel(trowel.plugin(), CHANNEL);
        clients.clear();
        on = false;
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        String text = new String(message, StandardCharsets.UTF_8);
        if (text.startsWith("v|")) {
            clients.put(player.getUniqueId(), List.of());
        }
    }

    private void tick() {
        clients.entrySet().removeIf(entry -> {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null) {
                return true;
            }
            List<String> now = messages(player);
            if (!now.equals(entry.getValue())) {
                for (String line : now) {
                    player.sendPluginMessage(trowel.plugin(), CHANNEL, line.getBytes(StandardCharsets.UTF_8));
                }
                entry.setValue(now);
            }
            return false;
        });
    }

    private List<String> messages(Player player) {
        Session session = trowel.existingSession(player);
        World world = player.getWorld();
        if (session == null || trowel.host().denyEdit(player) != null) {
            return List.of("s|cuboid");
        }
        Box box = session.selection(world);
        int[][] polygon = null;
        if (box != null && session.polygonal(world)) {
            List<Location> points = session.getPolygonPoints();
            polygon = new int[points.size()][];
            for (int i = 0; i < polygon.length; i++) {
                polygon[i] = new int[]{points.get(i).getBlockX(), points.get(i).getBlockZ()};
            }
        }
        return messages(box, corner(session.getPos1(), world), corner(session.getPos2(), world),
                session.getShape(), polygon);
    }

    private static int[] corner(Location at, World world) {
        return at == null || !world.equals(at.getWorld()) ? null : new int[]{at.getBlockX(), at.getBlockY(), at.getBlockZ()};
    }

    /** What the mod is told: the shape, then its points. A convex selection is shown as its box. */
    static List<String> messages(Box box, int[] pos1, int[] pos2, Session.Shape shape, int[][] polygon) {
        List<String> out = new ArrayList<>();
        if (box != null && polygon != null) {
            out.add("s|polygon2d");
            long area = box.volume();
            for (int i = 0; i < polygon.length; i++) {
                out.add("p2|" + i + "|" + polygon[i][0] + "|" + polygon[i][1] + "|" + area);
            }
            out.add("mm|" + box.minY() + "|" + box.maxY());
            return out;
        }
        if (box != null && shape == Session.Shape.SPHERE) {
            out.add("s|ellipsoid");
            out.add("e|0|" + (box.minX() + box.maxX()) / 2 + "|" + (box.minY() + box.maxY()) / 2 + "|"
                    + (box.minZ() + box.maxZ()) / 2);
            out.add("e|1|" + (box.maxX() - box.minX()) / 2 + "|" + (box.maxY() - box.minY()) / 2 + "|"
                    + (box.maxZ() - box.minZ()) / 2);
            return out;
        }
        if (box != null && shape == Session.Shape.CYLINDER) {
            out.add("s|cylinder");
            out.add("cyl|" + (box.minX() + box.maxX()) / 2 + "|" + box.minY() + "|" + (box.minZ() + box.maxZ()) / 2
                    + "|" + (box.maxX() - box.minX()) / 2.0 + "|" + (box.maxZ() - box.minZ()) / 2.0);
            out.add("mm|" + box.minY() + "|" + box.maxY());
            return out;
        }
        out.add("s|cuboid");
        long area = box == null ? -1 : box.volume();
        if (pos1 != null) {
            out.add("p|0|" + pos1[0] + "|" + pos1[1] + "|" + pos1[2] + "|" + area);
        }
        if (pos2 != null) {
            out.add("p|1|" + pos2[0] + "|" + pos2[1] + "|" + pos2[2] + "|" + area);
        }
        return out;
    }
}
