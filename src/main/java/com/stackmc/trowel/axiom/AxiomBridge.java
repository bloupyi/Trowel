package com.stackmc.trowel.axiom;

import com.stackmc.trowel.Chat;
import com.moulberry.axiom.AxiomPaper;
import com.stackmc.trowel.Trowel;
import com.stackmc.trowel.TrowelPlugin;
import com.stackmc.trowel.api.Box;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.yaml.snakeyaml.Yaml;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.logging.Level;

/**
 * Compatibility with Axiom (the client mod and its server plugin AxiomPaper).
 *
 * <p>Axiom is only active where Trowel is: a player gets the Axiom permission while the host
 * lets them build (for instance on their own plot), and loses it as soon as they leave.
 * On top of that, Trowel hooks into Axiom's protection hook, the one PlotSquared and WorldGuard
 * use: Axiom only places and breaks inside the buildable area, block by block and chunk by
 * chunk. Its world, game mode, teleport, time and entity actions are refused elsewhere.</p>
 *
 * <p>The server side of Axiom is built into Trowel ({@code com.moulberry.axiom}, ported from
 * AxiomPaper 6.0.1, MIT license) and started here. If the AxiomPaper plugin is installed it wins:
 * the built-in copy stays off and this bridge hooks into the plugin instead. Both are reached
 * the same way, through reflection on the classes of whichever runs.</p>
 */
public final class AxiomBridge implements Listener {

    public static final String PLUGIN_NAME = "AxiomPaper";
    /** The AxiomPaper release the built-in copy comes from. */
    public static final String VERSION = "6.0.1";
    /** Without it a player never gets the Axiom permission from Trowel. */
    public static final String PERMISSION = "trowel.axiom";
    /** AxiomPaper's own bypass of protection plugins: Trowel's checks step aside too. */
    public static final String BYPASS = "axiomadmin.bypass_region_checks";
    /** Axiom's file menu and blueprint import: like //schem upload, only for trowel.library.admin. */
    public static final String IMPORT = "axiom.can_import_blocks";
    public static final String IMPORT_ADMIN = "trowel.library.admin";
    private static final String BASE = "com.moulberry.axiom.";
    private static final int REFRESH_TICKS = 10;

    private final Trowel trowel;
    /** Where each player may build with Axiom, read off the main thread by AxiomPaper. */
    private final Map<UUID, Access> access = new ConcurrentHashMap<>();
    private final Map<UUID, PermissionAttachment> grants = new HashMap<>();
    private final List<Permission> permissions = new ArrayList<>();
    private final Map<String, Method> getters = new ConcurrentHashMap<>();
    /** Worlds Axiom changed since the last notice to the host. */
    private final java.util.Set<UUID> edited = ConcurrentHashMap.newKeySet();
    private BukkitTask task;
    /** Classes of the Axiom server side in use, {@code null} until hooked. */
    private ClassLoader axiom;
    private String version;
    /** The copy built into Trowel, when the AxiomPaper plugin is not installed. */
    private AxiomPaper builtIn;
    private String failure;
    /** Off once Trowel is disabled: the hook registered in AxiomPaper then allows everything. */
    private volatile boolean live;

    private record Access(UUID world, Box bounds) {

        boolean allows(World other, int x, int y, int z) {
            return other != null && world.equals(other.getUID()) && (bounds == null || bounds.contains(x, y, z));
        }

        /** A teleport is judged on the column: the height of the area does not count. */
        boolean allowsColumn(World other, int x, int z) {
            return other != null && world.equals(other.getUID())
                    && (bounds == null || bounds.contains(x, bounds.minY(), z));
        }
    }

    public AxiomBridge(Trowel trowel) {
        this.trowel = trowel;
    }

    public void enable() {
        if (!trowel.settings().axiomEnabled()) {
            return;
        }
        trowel.plugin().getServer().getPluginManager().registerEvents(this, trowel.plugin());
        Plugin found = Bukkit.getPluginManager().getPlugin(PLUGIN_NAME);
        if (found != null) {
            if (found.isEnabled()) {
                hook(found.getClass().getClassLoader(), found.getPluginMeta().getVersion());
            }
            return;
        }
        File folder = new File(trowel.plugin().getDataFolder(), "axiom");
        try {
            importAxiomPaperData(folder);
            registerPermissions();
            builtIn = new AxiomPaper(trowel.plugin(), folder, trowel.settings().axiomProtocolVersion(),
                    trowel.settings().axiomUnsupportedVersion());
            builtIn.enable();
        } catch (RuntimeException | LinkageError e) {
            failure = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
            trowel.plugin().getLogger().log(Level.WARNING, "Could not start Axiom.", e);
            if (builtIn != null) {
                builtIn.disable();
                builtIn = null;
            }
            return;
        }
        hook(AxiomPaper.class.getClassLoader(), VERSION);
    }

    /** The files of a former AxiomPaper (config, blueprints, heightmaps), copied once. */
    private void importAxiomPaperData(File folder) {
        File old = new File(trowel.plugin().getDataFolder().getParentFile(), PLUGIN_NAME);
        if (folder.exists() || !old.isDirectory()) {
            return;
        }
        try {
            TrowelPlugin.copy(old.toPath(), folder.toPath());
            trowel.plugin().getLogger().info("Imported the AxiomPaper files into plugins/Trowel/axiom.");
        } catch (IOException e) {
            trowel.plugin().getLogger().log(Level.WARNING, "Could not import plugins/AxiomPaper", e);
        }
    }

    public void disable() {
        live = false;
        if (task != null) {
            task.cancel();
        }
        grants.values().forEach(this::detach);
        grants.clear();
        access.clear();
        HandlerList.unregisterAll(this);
        if (builtIn != null) {
            builtIn.disable();
            builtIn = null;
        }
        permissions.forEach(Bukkit.getPluginManager()::removePermission);
        permissions.clear();
    }

    /** The axiom.* permissions, declared by Trowel only while its built-in Axiom runs. */
    private void registerPermissions() {
        Map<String, Object> raw;
        try (InputStream in = trowel.plugin().getResource("axiom/permissions.yml")) {
            // Plain YAML: Bukkit's configuration would split the dotted permission names.
            raw = in == null ? null : new Yaml().load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            raw = null;
        }
        if (raw == null) {
            return;
        }
        for (Permission permission : Permission.loadPermissions(raw, "Bad Axiom permission %s", PermissionDefault.OP)) {
            if (Bukkit.getPluginManager().getPermission(permission.getName()) == null) {
                Bukkit.getPluginManager().addPermission(permission);
                permissions.add(permission);
            }
        }
    }

    /**
     * After a configuration reload: the permissions granted so far are taken back, and granted
     * again with the configured node at the next refresh. {@code axiom.enabled} needs a restart.
     */
    public void reload() {
        grants.forEach((id, attachment) -> {
            detach(attachment);
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                player.recalculatePermissions();
            }
        });
        grants.clear();
    }

    /** AxiomPaper may enable after us. */
    @EventHandler
    public void onPluginEnable(PluginEnableEvent event) {
        if (!PLUGIN_NAME.equals(event.getPlugin().getName())) {
            return;
        }
        if (builtIn != null) {
            trowel.plugin().getLogger().warning("AxiomPaper was loaded while Trowel's built-in Axiom runs: "
                    + "restart the server so that only one of them answers the mod.");
        } else if (axiom == null) {
            hook(event.getPlugin().getClass().getClassLoader(), event.getPlugin().getPluginMeta().getVersion());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        access.remove(event.getPlayer().getUniqueId());
        grants.remove(event.getPlayer().getUniqueId());
    }

    private void hook(ClassLoader loader, String version) {
        try {
            registerIntegration(loader);
            listen(loader, "AxiomModifyWorldEvent", (event, player) -> {
                World world = (World) call(event, "getWorld");
                return allowed(player) && player.getWorld().equals(world);
            }, true);
            listen(loader, "AxiomGameModeChangeEvent", (event, player) -> {
                GameMode mode = (GameMode) call(event, "getGameMode");
                return allowed(player) && (mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR);
            }, false);
            listen(loader, "AxiomTeleportEvent", (event, player) -> {
                Location target = (Location) call(event, "getLocation");
                Access where = access.get(player.getUniqueId());
                return where != null && target != null
                        && where.allowsColumn(target.getWorld(), target.getBlockX(), target.getBlockZ());
            }, false);
            listen(loader, "AxiomUnknownTeleportEvent", (event, player) -> false, false);
            watchEdits(loader);
            for (String name : List.of("AxiomFlySpeedChangeEvent", "AxiomTimeChangeEvent", "AxiomSpawnEntityEvent",
                    "AxiomManipulateEntityEvent", "AxiomRemoveEntityEvent")) {
                listen(loader, name, (event, player) -> allowed(player), false);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            failure = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
            trowel.plugin().getLogger().log(Level.WARNING, "AxiomPaper found but incompatible, "
                    + "Axiom stays under its own rules.", e);
            return;
        }
        axiom = loader;
        this.version = version;
        live = true;
        task = Bukkit.getScheduler().runTaskTimer(trowel.plugin(), this::refresh, 1L, REFRESH_TICKS);
        trowel.plugin().getLogger().info("Axiom active (" + (builtIn != null ? "built in, " : "AxiomPaper plugin ") + version
                + "), only where building is allowed (permission " + String.join(", ", trowel.settings().axiomPermissions()) + ").");
    }

    // ------------------------------------------------------------------ access

    private boolean allowed(Player player) {
        return access.containsKey(player.getUniqueId());
    }

    private static boolean bypasses(Player player) {
        return player.hasPermission(BYPASS);
    }

    /**
     * Updates who may use Axiom, and where.
     *
     * <p>On the main thread: the host can only be asked there. AxiomPaper then reads the result
     * from its own threads.</p>
     */
    private void refresh() {
        List<String> nodes = trowel.settings().axiomPermissions();
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            boolean allowed = player.hasPermission(PERMISSION) && trowel.host().denyEdit(player) == null;
            if (allowed) {
                access.put(id, new Access(player.getWorld().getUID(), trowel.host().bounds(player, player.getWorld())));
            } else {
                access.remove(id);
            }
            PermissionAttachment attachment = grants.get(id);
            if (allowed && attachment == null) {
                attachment = player.addAttachment(trowel.plugin());
                for (String node : nodes) {
                    attachment.setPermission(node, true);
                }
                grants.put(id, attachment);
                // Set after the granted nodes: it wins over axiom.default, which includes it.
                attachment.setPermission(IMPORT, player.hasPermission(IMPORT_ADMIN));
                changed(player, true);
            } else if (allowed && attachment.getPermissions().get(IMPORT) != player.hasPermission(IMPORT_ADMIN)) {
                attachment.setPermission(IMPORT, player.hasPermission(IMPORT_ADMIN));
            } else if (!allowed && attachment != null) {
                detach(attachment);
                grants.remove(id);
                changed(player, false);
            }
        }
    }

    private void detach(PermissionAttachment attachment) {
        try {
            attachment.remove();
        } catch (IllegalArgumentException ignored) {
            // Already removed with the player.
        }
    }

    /** Axiom rereads permissions every tick; we still force its update, and tell the player. */
    private void changed(Player player, boolean active) {
        Object instance = axiomInstance();
        if (instance != null) {
            try {
                instance.getClass().getMethod("clearCachedPermissionsFor", UUID.class).invoke(instance, player.getUniqueId());
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Optional: AxiomPaper rereads the permissions on the next tick anyway.
            }
        }
        if (usesAxiom(player)) {
            Chat.bar(player, active ? "Axiom active here." : "Axiom paused: you cannot build here.",
                    active ? NamedTextColor.AQUA : NamedTextColor.GRAY);
        }
    }

    // ------------------------------------------------------------------- state

    /** Running, built in or as the AxiomPaper plugin. */
    public boolean present() {
        return builtIn != null || Bukkit.getPluginManager().getPlugin(PLUGIN_NAME) != null;
    }

    public boolean hooked() {
        return axiom != null;
    }

    public boolean builtIn() {
        return builtIn != null;
    }

    public String version() {
        return version;
    }

    public String failure() {
        return failure;
    }

    public boolean activeFor(Player player) {
        return allowed(player);
    }

    /** Does this player's client have Axiom? */
    public boolean usesAxiom(Player player) {
        Object instance = axiomInstance();
        if (instance == null) {
            return false;
        }
        try {
            return (boolean) instance.getClass().getMethod("canUseAxiom", Player.class).invoke(instance, player);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private Object axiomInstance() {
        if (axiom == null) {
            return null;
        }
        try {
            return Class.forName(BASE + "AxiomPaper", true, axiom).getField("PLUGIN").get(null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ events

    /**
     * Listens to an AxiomPaper event by name.
     *
     * @param decide  {@code true} if the action is allowed
     * @param replace {@code true}: the decision replaces the cancelled state (Axiom cancels by
     *                default a change in another world); otherwise it only cancels
     */
    private void listen(ClassLoader loader, String name, BiPredicate<Event, Player> decide, boolean replace)
            throws ClassNotFoundException {
        Class<? extends Event> type = Class.forName(BASE + "event." + name, true, loader).asSubclass(Event.class);
        Bukkit.getPluginManager().registerEvent(type, this, EventPriority.HIGHEST, (listener, event) -> {
            if (!type.isInstance(event) || !(event instanceof Cancellable cancellable)) {
                return;
            }
            Player player = playerOf(event);
            if (player == null || bypasses(player)) {
                return;
            }
            boolean ok = decide.test(event, player);
            if (replace) {
                cancellable.setCancelled(!ok);
            } else if (!ok) {
                cancellable.setCancelled(true);
            }
        }, trowel.plugin(), false);
    }

    /**
     * Tells the host when Axiom changed a world, as Trowel does after its own operations: the host
     * knows the world must be saved. Several edits in the same tick give a single notice.
     */
    private void watchEdits(ClassLoader loader) throws ClassNotFoundException {
        Class<? extends Event> type = Class.forName(BASE + "event.AxiomModifyWorldEvent", true, loader)
                .asSubclass(Event.class);
        Bukkit.getPluginManager().registerEvent(type, this, EventPriority.MONITOR, (listener, event) -> {
            if (!type.isInstance(event) || (event instanceof Cancellable cancellable && cancellable.isCancelled())
                    || !(call(event, "getWorld") instanceof World world)) {
                return;
            }
            UUID id = world.getUID();
            if (edited.add(id)) {
                Bukkit.getScheduler().runTask(trowel.plugin(), () -> {
                    edited.remove(id);
                    World still = Bukkit.getWorld(id);
                    if (still != null) {
                        trowel.host().changed(still, false);
                    }
                });
            }
        }, trowel.plugin(), true);
    }

    private Player playerOf(Event event) {
        Object player = call(event, "getPlayer");
        return player instanceof Player found ? found : null;
    }

    private Object call(Event event, String name) {
        try {
            Method method = getters.computeIfAbsent(event.getClass().getName() + "#" + name,
                    key -> find(event.getClass(), name));
            return method == null ? null : method.invoke(event);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static Method find(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    // -------------------------------------------------------------- protection

    /**
     * Hooks into AxiomPaper's {@code Integration.registerCustomIntegration}: the same door as
     * PlotSquared and WorldGuard, through a proxy since the interface is not compiled here.
     */
    private void registerIntegration(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> integration = Class.forName(BASE + "integration.Integration", true, loader);
        Class<?> custom = Class.forName(BASE + "integration.Integration$CustomIntegration", true, loader);
        Class<?> checker = Class.forName(BASE + "integration.SectionPermissionChecker", true, loader);
        Class<?> boxType = Class.forName(BASE + "integration.Box", true, loader);
        Object all = checker.getField("ALL_ALLOWED").get(null);
        Object none = checker.getField("NONE_ALLOWED").get(null);
        Method fromBoxes = checker.getMethod("fromAllowedBoxes", List.class);
        Constructor<?> box = boxType.getConstructor(int.class, int.class, int.class, int.class, int.class, int.class);

        Object proxy = Proxy.newProxyInstance(loader, new Class<?>[]{custom}, (self, method, args) -> switch (method.getName()) {
            case "canBreakBlock" -> {
                Block block = (Block) args[1];
                yield !live || canEdit((Player) args[0], block.getWorld(), block.getX(), block.getY(), block.getZ());
            }
            case "canPlaceBlock" -> {
                Location location = (Location) args[1];
                yield !live || canEdit((Player) args[0], location.getWorld(), location.getBlockX(), location.getBlockY(),
                        location.getBlockZ());
            }
            case "checkSection" -> !live ? all : section((Player) args[0], (World) args[1], (int) args[2], (int) args[3],
                    (int) args[4], all, none, fromBoxes, box);
            case "hashCode" -> System.identityHashCode(self);
            case "equals" -> self == args[0];
            case "toString" -> "Trowel";
            default -> null;
        });
        integration.getMethod("registerCustomIntegration", Plugin.class, custom).invoke(null, trowel.plugin(), proxy);
    }

    private boolean canEdit(Player player, World world, int x, int y, int z) {
        Access where = access.get(player.getUniqueId());
        return where != null && where.allows(world, x, y, z);
    }

    /** What Axiom may touch in a 16 x 16 x 16 chunk section, in coordinates local to the section. */
    private Object section(Player player, World world, int cx, int cy, int cz, Object all, Object none,
                           Method fromBoxes, Constructor<?> box) throws ReflectiveOperationException {
        Access where = access.get(player.getUniqueId());
        if (where == null || world == null || !where.world().equals(world.getUID())) {
            return none;
        }
        Box section = new Box(cx << 4, cy << 4, cz << 4, (cx << 4) + 15, (cy << 4) + 15, (cz << 4) + 15);
        if (where.bounds() == null) {
            return all;
        }
        Box inside = section.intersect(where.bounds());
        if (inside == null) {
            return none;
        }
        if (inside.equals(section)) {
            return all;
        }
        Object local = box.newInstance(inside.minX() - section.minX(), inside.minY() - section.minY(),
                inside.minZ() - section.minZ(), inside.maxX() - section.minX(), inside.maxY() - section.minY(),
                inside.maxZ() - section.minZ());
        return fromBoxes.invoke(null, List.of(local));
    }
}
