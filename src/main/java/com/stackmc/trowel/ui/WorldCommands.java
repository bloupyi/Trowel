package com.stackmc.trowel.ui;

import com.stackmc.trowel.Chat;
import com.stackmc.trowel.Trowel;
import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.engine.ChangeSet;
import com.stackmc.trowel.engine.Engine;
import com.stackmc.trowel.engine.EntityCopy;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.util.RayTraceResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Moving around like WorldEdit's navigation ({@code //thru}, {@code //jumpto}, {@code //ascend},
 * {@code //descend}, {@code //ceil} and the compass), liquids ({@code //drain}, {@code //fixwater},
 * {@code //fixlava}) and entities ({@code //remove}, {@code //butcher}).
 *
 * <p>Teleports stay inside the buildable area the host gives, and edits go through the history.</p>
 */
final class WorldCommands {

    static final String NAVIGATION = "Navigation";
    static final String CLEANUP = "Liquids and entities";
    static final String TREES = "Trees";
    private static final int THRU_DISTANCE = 64;

    private final Trowel trowel;
    private final Commands c;

    WorldCommands(Trowel trowel, Commands commands) {
        this.trowel = trowel;
        this.c = commands;
    }

    void define() {
        c.add("jumpto|j", NAVIGATION, "//jumpto", "Teleports onto the block you look at, from afar.",
                (p, a) -> jumpto(p), null);
        c.add("thru", NAVIGATION, "//thru", "Passes through the wall in front of you (or the floor, the ceiling).",
                (p, a) -> thru(p), null);
        c.add("ascend|asc", NAVIGATION, "//ascend [levels]", "Goes up to the next floor above, or several.",
                (p, a) -> climb(p, a.length > 0 ? Commands.integer(a[0], 1, 64, "Levels") : 1, true), c.args("n:1|2|3"));
        c.add("descend|desc", NAVIGATION, "//descend [levels]", "Goes down to the next floor below, or several.",
                (p, a) -> climb(p, a.length > 0 ? Commands.integer(a[0], 1, 64, "Levels") : 1, false), c.args("n:1|2|3"));
        c.add("ceil", NAVIGATION, "//ceil [clearance]",
                "Goes up under the ceiling above you and stands on a glass block, like WorldEdit.",
                (p, a) -> ceil(p, a.length > 0 ? Commands.integer(a[0], 0, 32, "Clearance") : 0), c.args("n:0|1|2"));
        c.add("navwand|compass", NAVIGATION, "//navwand",
                "Gives the navigation compass: left click jumps to the aimed block, right click passes through walls.",
                (p, a) -> {
                    Commands.give(p, trowel.items().navigationWand());
                    Chat.info(p, "Compass given: left click //jumpto, right click //thru.");
                }, null);

        String species = String.join("|", com.stackmc.trowel.engine.Trees.Species.ids());
        c.add("tree", TREES, "//tree <species> [height] [seed]",
                "Grows a tree at your feet: " + String.join(", ", com.stackmc.trowel.engine.Trees.Species.ids())
                        + ". Same seed, same tree.", this::tree, c.args("word:" + species, "n:8|12|16|24", "n:1|42"));
        c.add("forestgen|forest", TREES, "//forestgen <species[,species...]|mix> [density %] [height]",
                "Plants a forest on the ground of the selection (grass, dirt, sand, snow...), trees spaced by their size.",
                this::forest, c.args("word:" + species + "|mix", "n:20|50|80", "n:8|12|16"));
        c.add("drain", CLEANUP, "//drain <radius> [-w]",
                "Removes water and lava around you; -w also dries waterlogged blocks.", this::drain, c.args("n:5|10|20", "flag:-w"));
        c.add("fixwater", CLEANUP, "//fixwater <radius>",
                "Turns the flowing water around you into still water, spreading from where you stand.",
                (p, a) -> fix(p, a, Material.WATER), c.args("n:5|10|20"));
        c.add("fixlava", CLEANUP, "//fixlava <radius>",
                "Turns the flowing lava around you into still lava, spreading from where you stand.",
                (p, a) -> fix(p, a, Material.LAVA), c.args("n:5|10|20"));
        c.add("remove|rem", CLEANUP, "//remove <items|arrows|xp|boats|minecarts|tnt|falling|armorstands|frames|paintings|displays|all> <radius>",
                "Removes entities of that kind around you (all: everything but players and tamed animals); //undo brings them back.",
                this::remove, c.args("word:items|arrows|xp|boats|minecarts|tnt|falling|armorstands|frames|paintings|displays|all", "n:10|20|50"));
        c.add("butcher|kill", CLEANUP, "//butcher [radius] [-a] [-p]",
                "Removes the mobs around you (32 blocks by default); -a also animals, -p also named and tamed ones. //undo brings them back.",
                this::butcher, c.args("n:16|32|64", "flag:-a|-p", "flag:-a|-p"));
    }

    // ------------------------------------------------------------ navigation

    void jumpto(Player player) {
        RayTraceResult hit = player.rayTraceBlocks(Math.max(trowel.settings().reach(), 300), FluidCollisionMode.NEVER);
        if (hit == null || hit.getHitBlock() == null) {
            Chat.bar(player, "No block in sight.", net.kyori.adventure.text.format.NamedTextColor.RED);
            return;
        }
        Block block = hit.getHitBlock();
        World world = player.getWorld();
        int top = world.getMaxHeight() - 2;
        for (int y = block.getY() + 1; y <= top; y++) {
            if (free(world, block.getX(), y, block.getZ())) {
                go(player, block.getX(), y, block.getZ());
                return;
            }
        }
        Chat.error(player, "No room to stand above that block.");
    }

    void thru(Player player) {
        BlockFace face = facing(player);
        Block feet = player.getLocation().getBlock();
        World world = player.getWorld();
        boolean wall = false;
        for (int i = 1; i <= THRU_DISTANCE; i++) {
            Block at = feet.getRelative(face, i);
            if (at.getY() < world.getMinHeight() || at.getY() > world.getMaxHeight() - 2) {
                break;
            }
            if (!free(world, at.getX(), at.getY(), at.getZ())) {
                wall = true;
            } else if (wall) {
                int y = at.getY();
                // Going sideways, land on the ground past the wall rather than in the air.
                if (face.getModY() == 0) {
                    while (y > world.getMinHeight() && free(world, at.getX(), y - 1, at.getZ())
                            && feet.getY() - y < 3) {
                        y--;
                    }
                }
                go(player, at.getX(), y, at.getZ());
                return;
            }
        }
        Chat.error(player, wall ? "No way through within " + THRU_DISTANCE + " blocks." : "Nothing to pass through.");
    }

    private void climb(Player player, int levels, boolean up) {
        World world = player.getWorld();
        Block feet = player.getLocation().getBlock();
        int x = feet.getX();
        int z = feet.getZ();
        int y = feet.getY();
        int found = 0;
        int step = up ? 1 : -1;
        int floor = y;
        for (int at = y + step; at >= world.getMinHeight() + 1 && at <= world.getMaxHeight() - 2; at += step) {
            boolean standable = free(world, x, at, z) && !world.getBlockAt(x, at - 1, z).isPassable();
            // Going up, the next floor is past a solid block; going down, any lower floor counts.
            if (standable && (!up || !free(world, x, at - 1, z))) {
                if (up && at == y) {
                    continue;
                }
                floor = at;
                found++;
                if (found == levels) {
                    break;
                }
            }
        }
        if (found == 0) {
            Chat.error(player, up ? "No floor above you." : "No floor below you.");
            return;
        }
        go(player, x, floor, z);
        Chat.info(player, (up ? "Up " : "Down ") + found + " level" + (found > 1 ? "s" : "") + ".");
    }

    private void ceil(Player player, int clearance) {
        World world = player.getWorld();
        Block feet = player.getLocation().getBlock();
        int x = feet.getX();
        int z = feet.getZ();
        int ceiling = -1;
        for (int y = feet.getY() + 2; y <= world.getMaxHeight() - 1; y++) {
            if (!world.getBlockAt(x, y, z).isPassable()) {
                ceiling = y;
                break;
            }
        }
        if (ceiling < 0) {
            Chat.error(player, "No ceiling above you.");
            return;
        }
        int y = ceiling - 2 - clearance;
        if (y <= feet.getY()) {
            Chat.error(player, "You are already under the ceiling.");
            return;
        }
        Block floor = world.getBlockAt(x, y - 1, z);
        if (!inside(player, x, y, z)) {
            return;
        }
        if (floor.getType().isAir()) {
            floor.setType(Material.GLASS);
            trowel.host().changed(world, false);
        }
        go(player, x, y, z);
    }

    /** The direction you look, snapped to one of the six faces. */
    private static BlockFace facing(Player player) {
        float pitch = player.getLocation().getPitch();
        if (pitch > 60) {
            return BlockFace.DOWN;
        }
        if (pitch < -60) {
            return BlockFace.UP;
        }
        return player.getFacing();
    }

    /** Room for a player: feet and head pass through. */
    private static boolean free(World world, int x, int y, int z) {
        return world.getBlockAt(x, y, z).isPassable() && world.getBlockAt(x, y + 1, z).isPassable();
    }

    private boolean inside(Player player, int x, int y, int z) {
        Box bounds = trowel.host().bounds(player, player.getWorld());
        if (bounds != null && !bounds.contains(x, y, z)) {
            Chat.error(player, "That place is outside the buildable area.");
            return false;
        }
        return true;
    }

    private void go(Player player, int x, int y, int z) {
        if (!inside(player, x, y, z)) {
            return;
        }
        Location to = player.getLocation();
        to.setX(x + 0.5);
        to.setY(y);
        to.setZ(z + 0.5);
        player.setFallDistance(0);
        player.teleport(to);
    }

    // ----------------------------------------------------------------- trees

    private static com.stackmc.trowel.engine.Trees.Species species(String raw) {
        com.stackmc.trowel.engine.Trees.Species species = com.stackmc.trowel.engine.Trees.Species.parse(raw);
        if (species == null) {
            throw new IllegalArgumentException("Unknown species: " + raw + "."
                    + com.stackmc.trowel.Suggest.hint(raw, com.stackmc.trowel.engine.Trees.Species.ids())
                    + " Species: " + String.join(", ", com.stackmc.trowel.engine.Trees.Species.ids()) + ".");
        }
        return species;
    }

    private void tree(Player player, String[] args) {
        com.stackmc.trowel.engine.Trees.Species species = species(Commands.need(args, 0, "//tree <species> [height] [seed]"));
        int height = args.length > 1 ? Commands.integer(args[1], 4, 64, "Height") : species.size();
        long seed = args.length > 2 ? Commands.integer(args[2], 0, Integer.MAX_VALUE, "Seed")
                : java.util.concurrent.ThreadLocalRandom.current().nextInt(1, 1_000_000);
        Block f = Commands.feet(player);
        int x = f.getX();
        int y = f.getY();
        int z = f.getZ();
        Box reads = new Box(x - height, y - 4, z - height, x + height, y + height * 2, z + height);
        c.unclip();
        trowel.engine().submit(player, Engine.Job.of("Tree", player.getWorld(), reads, context -> {
            ChangeSet changes = context.changes();
            com.stackmc.trowel.engine.Trees.place(changes, context.view(), species, height, seed, x, y, z);
            return changes;
        }).then(count -> {
            if (count > 0) {
                Chat.hint(player, species.id() + " " + height + ", seed " + seed + ": //tree " + species.id() + " "
                        + height + " " + seed + " gives the same one.");
            }
        }));
    }

    private void forest(Player player, String[] args) {
        String usage = "//forestgen <species[,species...]|mix> [density %] [height]";
        String raw = Commands.need(args, 0, usage).toLowerCase(Locale.ROOT);
        List<com.stackmc.trowel.engine.Trees.Species> kinds = new ArrayList<>();
        if (raw.equals("mix")) {
            kinds.addAll(List.of(com.stackmc.trowel.engine.Trees.Species.OAK, com.stackmc.trowel.engine.Trees.Species.BIRCH,
                    com.stackmc.trowel.engine.Trees.Species.SPRUCE, com.stackmc.trowel.engine.Trees.Species.DARK_OAK));
        } else {
            for (String part : raw.split(",")) {
                kinds.add(species(part));
            }
        }
        int density = args.length > 1 ? Commands.integer(args[1], 1, 100, "Density") : 40;
        Integer fixed = args.length > 2 ? Commands.integer(args[2], 4, 64, "Height") : null;
        Box box = c.region(player);
        com.stackmc.trowel.geom.Region shape = trowel.session(player).region(player.getWorld());
        c.unclip();
        int tallest = fixed != null ? fixed : kinds.stream().mapToInt(com.stackmc.trowel.engine.Trees.Species::size).max().orElse(12);
        int grow = (int) Math.ceil(tallest * 1.2);
        Box reads = new Box(box.minX() - grow, box.minY() - 4, box.minZ() - grow, box.maxX() + grow,
                box.maxY() + grow * 2, box.maxZ() + grow);
        long seed = java.util.concurrent.ThreadLocalRandom.current().nextLong();
        trowel.engine().submit(player, Engine.Job.of("Forest", player.getWorld(), reads, context -> {
            ChangeSet changes = context.changes();
            java.util.Random random = new java.util.Random(seed);
            int cell = Math.max(4, (int) Math.round(tallest * 0.45));
            context.progress().phase("planting", (box.width() / cell + 1));
            for (int gx = box.minX(); gx <= box.maxX(); gx += cell) {
                context.progress().tick(1);
                for (int gz = box.minZ(); gz <= box.maxZ(); gz += cell) {
                    if (random.nextInt(100) >= density) {
                        continue;
                    }
                    int x = Math.min(box.maxX(), gx + random.nextInt(cell));
                    int z = Math.min(box.maxZ(), gz + random.nextInt(cell));
                    for (int y = box.maxY(); y > box.minY(); y--) {
                        Material type = context.view().type(x, y - 1, z);
                        if (type.isAir() || com.stackmc.trowel.engine.Trees.replaceable(type)) {
                            continue;
                        }
                        if (com.stackmc.trowel.engine.Trees.ground(type) && (shape == null || shape.contains(x, y, z))) {
                            com.stackmc.trowel.engine.Trees.Species kind = kinds.get(random.nextInt(kinds.size()));
                            int base = fixed != null ? fixed : kind.size();
                            int height = Math.max(4, (int) Math.round(base * (0.8 + random.nextDouble() * 0.4)));
                            com.stackmc.trowel.engine.Trees.place(changes, context.view(), kind, height,
                                    random.nextLong(), x, y, z);
                        }
                        break;
                    }
                }
            }
            return changes;
        }));
    }

    // --------------------------------------------------------------- liquids

    private void drain(Player player, String[] args) {
        String[] rest = Commands.plain(args);
        int r = Commands.integer(Commands.need(rest, 0, "//drain <radius> [-w]"), 1, 64, "Radius");
        boolean waterlogged = Commands.flags(args).contains("w");
        Block f = Commands.feet(player);
        int cx = f.getX();
        int cy = f.getY();
        int cz = f.getZ();
        Box box = new Box(cx - r, cy - r, cz - r, cx + r, cy + r, cz + r);
        BlockData air = trowel.air();
        c.run(player, "Drain", box, context -> {
            ChangeSet changes = context.changes();
            for (int x = box.minX(); x <= box.maxX(); x++) {
                for (int y = box.minY(); y <= box.maxY(); y++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        int dx = x - cx;
                        int dy = y - cy;
                        int dz = z - cz;
                        if (dx * dx + dy * dy + dz * dz > r * r + r) {
                            continue;
                        }
                        BlockData data = context.view().get(x, y, z);
                        Material type = data.getMaterial();
                        if (type == Material.WATER || type == Material.LAVA || type == Material.BUBBLE_COLUMN) {
                            changes.set(x, y, z, air);
                        } else if (waterlogged && data instanceof Waterlogged wet && wet.isWaterlogged()) {
                            Waterlogged dry = (Waterlogged) wet.clone();
                            dry.setWaterlogged(false);
                            changes.set(x, y, z, dry);
                        }
                    }
                }
            }
            return changes;
        });
    }

    /** From where you stand, through connected liquid of that kind, every flowing block becomes a source. */
    private void fix(Player player, String[] args, Material liquid) {
        String name = liquid == Material.WATER ? "//fixwater" : "//fixlava";
        int r = Commands.integer(Commands.need(args, 0, name + " <radius>"), 1, 64, "Radius");
        Block f = Commands.feet(player);
        int cx = f.getX();
        int cy = f.getY();
        int cz = f.getZ();
        Box box = new Box(cx - r, cy - r, cz - r, cx + r, cy + 1, cz + r);
        BlockData still = liquid.createBlockData();
        c.run(player, liquid == Material.WATER ? "Fix water" : "Fix lava", box, context -> {
            ChangeSet changes = context.changes();
            it.unimi.dsi.fastutil.longs.LongOpenHashSet seen = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
            java.util.ArrayDeque<int[]> queue = new java.util.ArrayDeque<>();
            // Start from the liquid at your feet, or just below.
            for (int dy = 0; dy >= -2; dy--) {
                if (context.view().type(cx, cy + dy, cz) == liquid) {
                    queue.add(new int[]{cx, cy + dy, cz});
                    seen.add(com.stackmc.trowel.api.Keys.pack(cx, cy + dy, cz));
                    break;
                }
            }
            if (queue.isEmpty()) {
                throw new IllegalArgumentException("Stand in or just above the " + liquid.name().toLowerCase(Locale.ROOT) + ".");
            }
            int[][] steps = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, -1, 0}};
            while (!queue.isEmpty()) {
                int[] at = queue.poll();
                BlockData data = context.view().get(at[0], at[1], at[2]);
                if (data instanceof Levelled level && level.getLevel() != 0) {
                    changes.set(at[0], at[1], at[2], still);
                }
                for (int[] s : steps) {
                    int x = at[0] + s[0];
                    int y = at[1] + s[1];
                    int z = at[2] + s[2];
                    if (!box.contains(x, y, z) || !seen.add(com.stackmc.trowel.api.Keys.pack(x, y, z))) {
                        continue;
                    }
                    Material type = context.view().type(x, y, z);
                    if (type == liquid) {
                        queue.add(new int[]{x, y, z});
                    } else if (type.isAir() && y < cy + 1) {
                        changes.set(x, y, z, still);
                        queue.add(new int[]{x, y, z});
                    }
                }
            }
            return changes;
        });
    }

    // -------------------------------------------------------------- entities

    private void remove(Player player, String[] args) {
        String usage = "//remove <kind> <radius>";
        String kind = Commands.need(args, 0, usage).toLowerCase(Locale.ROOT);
        int r = Commands.integer(Commands.need(args, 1, usage), 1, 512, "Radius");
        List<Entity> found = new ArrayList<>();
        for (Entity entity : player.getNearbyEntities(r, r, r)) {
            if (entity instanceof Player || !matches(kind, entity)) {
                continue;
            }
            found.add(entity);
        }
        take(player, found, "Remove " + kind);
    }

    private static boolean matches(String kind, Entity entity) {
        return switch (kind) {
            case "items", "item" -> entity instanceof Item;
            case "arrows", "arrow" -> entity instanceof org.bukkit.entity.AbstractArrow;
            case "xp", "orbs" -> entity instanceof org.bukkit.entity.ExperienceOrb;
            case "boats", "boat" -> entity instanceof org.bukkit.entity.Boat;
            case "minecarts", "carts" -> entity instanceof org.bukkit.entity.Minecart;
            case "tnt" -> entity instanceof org.bukkit.entity.TNTPrimed;
            case "falling", "fallingblocks" -> entity instanceof org.bukkit.entity.FallingBlock;
            case "armorstands", "armorstand" -> entity instanceof org.bukkit.entity.ArmorStand;
            case "frames", "itemframes" -> entity instanceof org.bukkit.entity.ItemFrame;
            case "paintings" -> entity instanceof org.bukkit.entity.Painting;
            case "displays" -> entity instanceof org.bukkit.entity.Display;
            case "all" -> !(entity instanceof Tameable tame && tame.isTamed());
            default -> throw new IllegalArgumentException("Unknown kind: " + kind + ". items, arrows, xp, boats, "
                    + "minecarts, tnt, falling, armorstands, frames, paintings, displays or all.");
        };
    }

    private void butcher(Player player, String[] args) {
        java.util.Set<String> flags = Commands.flags(args);
        String[] rest = Commands.plain(args);
        int r = rest.length > 0 ? Commands.integer(rest[0], 1, 512, "Radius") : 32;
        boolean animals = flags.contains("a");
        boolean pets = flags.contains("p");
        List<Entity> found = new ArrayList<>();
        for (Entity entity : player.getNearbyEntities(r, r, r)) {
            if (!(entity instanceof org.bukkit.entity.Mob) || entity instanceof Player) {
                continue;
            }
            boolean hostile = entity instanceof org.bukkit.entity.Enemy;
            if (!hostile && !animals) {
                continue;
            }
            if (!pets && (entity.customName() != null || entity instanceof Tameable tame && tame.isTamed())) {
                continue;
            }
            found.add(entity);
        }
        take(player, found, "Butcher");
    }

    /** Takes these entities out through the history, inside the buildable area. */
    private void take(Player player, List<Entity> entities, String label) {
        if (entities.isEmpty()) {
            Chat.info(player, label + ": nothing found.");
            return;
        }
        List<EntityCopy.Live> live = new ArrayList<>();
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (Entity entity : entities) {
            EntityCopy.Live copy = EntityCopy.live(entity);
            if (copy == null) {
                continue;
            }
            live.add(copy);
            Location at = entity.getLocation();
            minX = Math.min(minX, at.getBlockX());
            minY = Math.min(minY, at.getBlockY());
            minZ = Math.min(minZ, at.getBlockZ());
            maxX = Math.max(maxX, at.getBlockX());
            maxY = Math.max(maxY, at.getBlockY());
            maxZ = Math.max(maxZ, at.getBlockZ());
        }
        if (live.isEmpty()) {
            Chat.info(player, label + ": nothing that can be removed.");
            return;
        }
        Box box = new Box(minX, minY, minZ, maxX, maxY, maxZ);
        trowel.engine().submit(player, Engine.Job.of(label, player.getWorld(), box, context -> {
            ChangeSet changes = context.changes();
            live.forEach(changes::remove);
            return changes;
        }).unprotected());
    }
}
