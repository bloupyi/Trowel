package com.stackmc.trowel.engine;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.geom.Region;
import com.stackmc.trowel.geom.Transform;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * An entity of a clipboard (item frame, armor stand, display, painting...): where it stands,
 * where it looks, and its data as Paper serializes it.
 *
 * @param turn how the clipboard turned since the copy, as a 3x3 matrix by rows: a hanging
 *             entity's wall turns with it when it is placed
 */
public record EntityCopy(double x, double y, double z, float yaw, float pitch, int[] turn, byte[] data) {

    public static final int[] IDENTITY = {1, 0, 0, 0, 1, 0, 0, 0, 1};

    /** An entity of the world, with its id: a cut removes it, an undo brings it back. */
    public record Live(UUID id, EntityCopy copy) {
    }

    /** The entities whose feet are in the box (and the region), players aside. Main thread. */
    public static List<Live> capture(World world, Box box, Region region) {
        List<Live> out = new ArrayList<>();
        BoundingBox area = new BoundingBox(box.minX(), box.minY(), box.minZ(), box.maxX() + 1, box.maxY() + 1,
                box.maxZ() + 1);
        for (Entity entity : world.getNearbyEntities(area)) {
            Location at = entity.getLocation();
            if (entity instanceof Player || !area.contains(at.toVector())
                    || (region != null && !region.contains(at.getBlockX(), at.getBlockY(), at.getBlockZ()))) {
                continue;
            }
            Live live = live(entity);
            if (live != null) {
                out.add(live);
            }
        }
        return out;
    }

    /** This entity as it is now, or {@code null} if it cannot be saved. Main thread. */
    public static Live live(Entity entity) {
        Location at = entity.getLocation();
        byte[] data;
        try {
            data = Bukkit.getUnsafe().serializeEntity(entity);
        } catch (RuntimeException notSaved) {
            return null;
        }
        return new Live(entity.getUniqueId(), new EntityCopy(at.getX(), at.getY(), at.getZ(), at.getYaw(),
                at.getPitch(), IDENTITY, data));
    }

    /** Puts it in the world; its id, or {@code null} if the server refused it. Main thread. */
    public UUID spawn(World world) {
        try {
            Entity entity = Bukkit.getUnsafe().deserializeEntity(data, world);
            if (entity instanceof Hanging hanging && turn != IDENTITY) {
                BlockFace face = hanging.getFacing();
                int[] v = apply(turn, face.getModX(), face.getModY(), face.getModZ());
                for (BlockFace candidate : BlockFace.values()) {
                    if (candidate.isCartesian() && candidate.getModX() == v[0] && candidate.getModY() == v[1]
                            && candidate.getModZ() == v[2]) {
                        hanging.setFacingDirection(candidate, true);
                    }
                }
            }
            return entity.spawnAt(new Location(world, x, y, z, yaw, pitch)) ? entity.getUniqueId() : null;
        } catch (RuntimeException refused) {
            return null;
        }
    }

    public EntityCopy shift(double dx, double dy, double dz) {
        return new EntityCopy(x + dx, y + dy, z + dz, yaw, pitch, turn, data);
    }

    /**
     * Turned like the blocks around the origin block: block (0, 0, 0) stays in place, so a point
     * turns around its center (0.5, 0.5, 0.5).
     */
    public EntityCopy transformed(Transform transform) {
        int[] m = matrix(transform);
        double[] p = applyCentered(m, x, y, z);
        return new EntityCopy(p[0], p[1], p[2], (float) transform.yaw(yaw), pitch, multiply(m, turn), data);
    }

    /** Turned by any angle around the vertical axis through the origin block, clockwise seen from above. */
    public EntityCopy turned(double degrees) {
        double a = Math.toRadians(degrees);
        double cx = x - 0.5;
        double cz = z - 0.5;
        return new EntityCopy(cx * Math.cos(a) - cz * Math.sin(a) + 0.5, y, cx * Math.sin(a) + cz * Math.cos(a) + 0.5,
                yaw + (float) degrees, pitch, turn, data);
    }

    static int[] matrix(Transform transform) {
        int[] a = transform.apply(1, 0, 0);
        int[] b = transform.apply(0, 1, 0);
        int[] c = transform.apply(0, 0, 1);
        return new int[]{a[0], b[0], c[0], a[1], b[1], c[1], a[2], b[2], c[2]};
    }

    static int[] apply(int[] m, int x, int y, int z) {
        return new int[]{m[0] * x + m[1] * y + m[2] * z, m[3] * x + m[4] * y + m[5] * z, m[6] * x + m[7] * y + m[8] * z};
    }

    private static double[] applyCentered(int[] m, double x, double y, double z) {
        double cx = x - 0.5;
        double cy = y - 0.5;
        double cz = z - 0.5;
        return new double[]{m[0] * cx + m[1] * cy + m[2] * cz + 0.5, m[3] * cx + m[4] * cy + m[5] * cz + 0.5,
                m[6] * cx + m[7] * cy + m[8] * cz + 0.5};
    }

    private static int[] multiply(int[] a, int[] b) {
        int[] out = new int[9];
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                out[r * 3 + c] = a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c];
            }
        }
        return out;
    }
}
