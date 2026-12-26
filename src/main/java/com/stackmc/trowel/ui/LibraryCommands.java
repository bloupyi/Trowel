package com.stackmc.trowel.ui;

import com.stackmc.trowel.Chat;
import com.stackmc.trowel.PaletteStore;
import com.stackmc.trowel.SchematicDownloads;
import com.stackmc.trowel.SchematicLibrary;
import com.stackmc.trowel.Trowel;
import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.brush.BrushSettings;
import com.stackmc.trowel.engine.Batch;
import com.stackmc.trowel.engine.Clipboard;
import com.stackmc.trowel.engine.Engine;
import com.stackmc.trowel.engine.EntityCopy;
import com.stackmc.trowel.engine.Progress;
import com.stackmc.trowel.pattern.Masks;
import com.stackmc.trowel.pattern.Patterns;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What is kept: the shared schematic library, named patterns and masks, and the detailed
 * history (undo a single operation, inside the selection, or of a brush).
 */
final class LibraryCommands {

    static final String LIBRARY = "Library";
    private static final String HISTORY = "History";
    private static final int PAGE = 10;

    private final Trowel trowel;
    private final Commands c;
    /** Players whose download is being made: one at a time, each holds a whole schematic in memory. */
    /** Overwrites and deletes anyone's schematics, and is the only one to bring files in. */
    static final String ADMIN = "trowel.library.admin";
    private final java.util.Set<java.util.UUID> exporting = new java.util.HashSet<>();

    LibraryCommands(Trowel trowel, Commands commands) {
        this.trowel = trowel;
        this.c = commands;
    }

    void define() {
        c.add("schem|schematic|lib", LIBRARY,
                "//schem <save|load|list|info|download|upload|import|delete> [name] [schem|litematic|raw] [-p] [-c] [-e]",
                "The shared library: save stores the selection (-c: the clipboard instead, -p: private, -e: with "
                        + "its entities), load brings it back, list shows the thumbnails, download gives a link to the "
                        + "file (schem: WorldEdit, litematic: Litematica, raw: Trowel's own), upload gives a link to "
                        + "send a .schem or .tsch into the library, import takes one from plugins/Trowel/import "
                        + "(upload and import: admins only, trowel.library.admin).",
                this::schem,
                (player, args) -> args.length == 1
                        ? Commands.filter(player.hasPermission(ADMIN)
                        ? List.of("save", "load", "list", "info", "download", "upload", "import", "delete")
                        : List.of("save", "load", "list", "info", "download", "delete"), args[0])
                        : args.length == 2 && args[0].equalsIgnoreCase("import") && player.hasPermission(ADMIN)
                        ? Commands.filter(importable(), args[1])
                        : args.length == 2 && !args[0].equalsIgnoreCase("save") && !args[0].equalsIgnoreCase("upload")
                        ? Commands.filter(trowel.library().list(player.getUniqueId(), "").stream()
                        .map(SchematicLibrary.Entry::name).toList(), args[1])
                        : args.length == 3 && args[0].equalsIgnoreCase("download")
                        ? Commands.filter(List.of("schem", "litematic", "raw"), args[2])
                        : List.of());
        c.add("pattern", LIBRARY, "//pattern <save|list|show|delete> [name] [pattern]",
                "Named patterns: //pattern save stones 60%stone,40%andesite, then @stones wherever a pattern is asked.",
                (p, a) -> named(p, a, trowel.patterns(), "pattern", true), namedCompleter(true));
        c.add("mask", LIBRARY, "//mask <save|list|show|delete> [name] [mask]",
                "Named masks: //mask save ground #surface&!water, then @ground wherever a mask is asked.",
                (p, a) -> named(p, a, trowel.masks(), "mask", false), namedCompleter(false));
        c.add("formula|formulas|fx", LIBRARY, "//formula <save|list|show|delete> [name] [text]",
                "Math formulas: //formula save hills perlin(fo:5) 48 80, then //terrain $hills. Also in //poly shape, "
                        + "//spline expr, //generate. A formula can hold several arguments.",
                this::formula, (player, args) -> args.length == 1
                        ? Commands.filter(List.of("save", "list", "show", "delete"), args[0])
                        : args.length == 2 && !args[0].equalsIgnoreCase("save")
                        ? Commands.filter(new ArrayList<>(trowel.formulas().of(player.getUniqueId()).keySet()), args[1])
                        : List.of());
        c.add("history|hist", HISTORY, "//history [page]",
                "The latest operations: click to undo up to one, or only that one.", this::history, c.args("n:1|2"));
    }

    // -------------------------------------------------------------- schematics

    private void schem(Player player, String[] args) {
        String sub = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        String[] plain = Commands.plain(args);
        SchematicLibrary library = trowel.library();
        boolean admin = player.hasPermission(ADMIN);
        switch (sub) {
            case "save" -> {
                String name = Commands.need(plain, 1, "//schem save <name> [-p]").toLowerCase(Locale.ROOT);
                if (!SchematicLibrary.validName(name)) {
                    throw new IllegalArgumentException("Name: lowercase letters, digits, _ and -, 32 at most.");
                }
                boolean shared = !Commands.flags(args).contains("p");
                boolean entities = Commands.flags(args).contains("e");
                java.util.function.Consumer<Clipboard> store = clipboard -> {
                    BukkitTask shown = waiting(player, "Saving " + name);
                    library.save(player.getUniqueId(), player.getName(), admin, name, clipboard, shared, error -> {
                        shown.cancel();
                        if (error != null) {
                            Chat.error(player, "Saving: " + error);
                            return;
                        }
                        Chat.info(player, "Schematic saved: ", name + " " + clipboard.size()
                                + (shared ? " (shared)" : " (private)"));
                        info(player, library.find(name));
                    });
                };
                Box selection = trowel.selection(player);
                if (selection != null && !Commands.flags(args).contains("c")) {
                    // Saving the selection reads the world: only where the player may build.
                    String denied = trowel.host().denyEdit(player);
                    if (denied != null) {
                        throw new IllegalArgumentException(denied);
                    }
                    if (selection.volume() > trowel.settings().maxCopyBlocks(player)) {
                        throw new IllegalArgumentException("Selection too large: " + selection.volume()
                                + " blocks, the maximum is " + trowel.settings().maxCopyBlocks(player) + " to copy.");
                    }
                    org.bukkit.World world = player.getWorld();
                    org.bukkit.block.Block origin = Commands.feet(player);
                    com.stackmc.trowel.geom.Region shape = trowel.session(player).region(world);
                    trowel.engine().read(player, world, selection, "Copy",
                            context -> Clipboard.copy(context, selection, shape, world.getUID(), origin.getX(),
                                    origin.getY(), origin.getZ()),
                            copied -> {
                                Clipboard clipboard = entities
                                        ? copied.withEntities(EntityCopy.capture(world, selection, shape)) : copied;
                                trowel.session(player).takeClipboard(clipboard);
                                store.accept(clipboard);
                            });
                    return;
                }
                Clipboard clipboard = trowel.session(player).getClipboard();
                if (clipboard == null) {
                    throw new IllegalArgumentException("Nothing to save: select an area, or //copy first.");
                }
                store.accept(clipboard);
            }
            case "load" -> {
                String name = Commands.need(plain, 1, "//schem load <name>");
                SchematicLibrary.Entry entry = library.find(name);
                if (entry == null || !entry.visibleTo(player.getUniqueId())) {
                    throw new IllegalArgumentException("Unknown schematic: " + name + ". //schem list for the library.");
                }
                Chat.info(player, "Loading ", entry.name() + "...");
                BukkitTask shown = waiting(player, "Loading " + entry.name());
                library.load(entry.name(), clipboard -> {
                    shown.cancel();
                    trowel.session(player).takeClipboard(clipboard);
                    Chat.info(player, "Clipboard: ", entry.name() + " (" + clipboard.size() + ")");
                    Chat.hint(player, "//paste to place it, //rotate and //flip to turn it.");
                }, error -> {
                    shown.cancel();
                    Chat.error(player, "Loading: " + error);
                });
            }
            case "info" -> {
                SchematicLibrary.Entry entry = library.find(Commands.need(plain, 1, "//schem info <name>"));
                if (entry == null || !entry.visibleTo(player.getUniqueId())) {
                    throw new IllegalArgumentException("Unknown schematic.");
                }
                info(player, entry);
            }
            case "download", "dl" -> {
                String usage = "//schem download <name> [schem|litematic|raw]";
                SchematicLibrary.Entry entry = library.find(Commands.need(plain, 1, usage));
                if (entry == null || !entry.visibleTo(player.getUniqueId())) {
                    throw new IllegalArgumentException("Unknown schematic.");
                }
                SchematicLibrary.Format format = switch (plain.length > 2 ? plain[2].toLowerCase(Locale.ROOT) : "schem") {
                    case "schem", "worldedit", "we" -> SchematicLibrary.Format.SCHEM;
                    case "litematic", "litematica", "lite" -> SchematicLibrary.Format.LITEMATIC;
                    case "raw", "tsch" -> SchematicLibrary.Format.RAW;
                    default -> throw new IllegalArgumentException("Usage: " + usage);
                };
                if (!trowel.downloads().running()) {
                    throw new IllegalArgumentException("Downloads are off: set download.port in Trowel's config.yml.");
                }
                if (!exporting.add(player.getUniqueId())) {
                    throw new IllegalArgumentException("A download is already being prepared.");
                }
                BukkitTask shown = waiting(player, "Download: preparing " + entry.name());
                library.export(entry.name(), format, Bukkit.getUnsafe().getDataVersion(), bytes -> {
                    shown.cancel();
                    exporting.remove(player.getUniqueId());
                    String file = entry.name() + format.extension;
                    String url = trowel.downloads().offer(player.getUniqueId(), file, bytes);
                    player.sendMessage(Component.text("  [download " + file + "]", NamedTextColor.AQUA)
                            .clickEvent(ClickEvent.openUrl(url))
                            .hoverEvent(HoverEvent.showText(Component.text(url))));
                    Chat.hint(player, switch (format) {
                        case SCHEM -> "For WorldEdit (and FAWE, Axiom): markers are not included.";
                        case LITEMATIC -> "For Litematica: markers are not included.";
                        case RAW -> "Trowel's own format (.tsch), markers included.";
                    } + " The link works " + SchematicDownloads.LIFETIME_MINUTES + " min.");
                }, error -> {
                    shown.cancel();
                    exporting.remove(player.getUniqueId());
                    Chat.error(player, "Download: " + error);
                });
            }
            case "upload", "up" -> {
                denyImport(player);
                String name = newName(player, Commands.need(plain, 1, "//schem upload <name> [-p]"));
                if (!trowel.downloads().running()) {
                    throw new IllegalArgumentException("Uploads are off: set download.port in Trowel's config.yml.");
                }
                boolean shared = !Commands.flags(args).contains("p");
                String url = trowel.downloads().receive(player.getUniqueId(), name, bytes -> imported(player, admin, name, shared, bytes));
                player.sendMessage(Component.text("  [send a .schem or .tsch as " + name + "]", NamedTextColor.AQUA)
                        .clickEvent(ClickEvent.openUrl(url))
                        .hoverEvent(HoverEvent.showText(Component.text(url))));
                Chat.hint(player, "The link works once, " + SchematicDownloads.LIFETIME_MINUTES + " min.");
            }
            case "import" -> {
                denyImport(player);
                String file = Commands.need(plain, 1, "//schem import <file> <name> [-p]");
                java.io.File folder = new java.io.File(trowel.plugin().getDataFolder(), "import");
                java.io.File source = new java.io.File(folder, file);
                if (file.contains("/") || file.contains("\\") || file.startsWith(".") || !source.isFile()) {
                    throw new IllegalArgumentException("No file " + file + " in plugins/Trowel/import. There: "
                            + String.join(", ", importable()));
                }
                String name = newName(player, Commands.need(plain, 2, "//schem import <file> <name> [-p]"));
                boolean shared = !Commands.flags(args).contains("p");
                byte[] bytes;
                try {
                    bytes = java.nio.file.Files.readAllBytes(source.toPath());
                } catch (java.io.IOException e) {
                    throw new IllegalArgumentException("Could not read " + file + ": " + e.getMessage());
                }
                imported(player, admin, name, shared, bytes);
            }
            case "delete", "remove" -> {
                String error = library.delete(Commands.need(plain, 1, "//schem delete <name>"), player.getUniqueId(), admin);
                if (error != null) {
                    throw new IllegalArgumentException(error);
                }
                Chat.info(player, "Schematic deleted.");
            }
            case "list", "search" -> list(player, plain.length > 1 ? plain[1] : "");
            default -> list(player, sub);
        }
    }

    /** A free name for a new schematic, or the player's own one to overwrite. */
    private String newName(Player player, String raw) {
        String name = raw.toLowerCase(Locale.ROOT);
        if (!SchematicLibrary.validName(name)) {
            throw new IllegalArgumentException("Name: lowercase letters, digits, _ and -, 32 at most.");
        }
        SchematicLibrary.Entry taken = trowel.library().find(name);
        if (taken != null && !taken.author().equals(player.getUniqueId()) && !player.hasPermission(ADMIN)) {
            throw new IllegalArgumentException("'" + name + "' is already taken by " + taken.authorName() + ".");
        }
        return name;
    }

    /** Files waiting in plugins/Trowel/import. */
    private List<String> importable() {
        String[] names = new java.io.File(trowel.plugin().getDataFolder(), "import")
                .list((dir, n) -> n.endsWith(".schem") || n.endsWith(".tsch"));
        return names == null ? List.of() : List.of(names);
    }

    /**
     * Files from outside (upload, import) may hold command blocks, spawners, primed TNT, signs that
     * run commands...: only admins bring them in, so their content is not filtered.
     */
    static void denyImport(Player player) {
        if (!player.hasPermission(ADMIN)) {
            throw new IllegalArgumentException("Importing schematics is for admins (" + ADMIN + "): a file can hold "
                    + "command blocks, spawners or other unsafe data. Ask an admin to import it; //schem save, load "
                    + "and download stay open.");
        }
    }

    /** A file brought from elsewhere goes into the library, and into the player's clipboard. */
    private void imported(Player player, boolean admin, String name, boolean shared, byte[] bytes) {
        // An upload arrives up to 10 minutes after its link: the player may have left or lost the permission.
        if (!player.isOnline()) {
            return;
        }
        try {
            denyImport(player);
        } catch (IllegalArgumentException e) {
            Chat.error(player, "Import: " + e.getMessage());
            return;
        }
        Chat.info(player, "Importing ", name + "...");
        SchematicLibrary library = trowel.library();
        BukkitTask shown = waiting(player, "Importing " + name);
        library.read(bytes, trowel.settings().maxCopyBlocks(player), (clipboard, note) -> {
            if (note != null) {
                Chat.hint(player, note);
            }
            library.save(player.getUniqueId(), player.getName(), admin, name, clipboard, shared, error -> {
                shown.cancel();
                if (error != null) {
                    Chat.error(player, "Import: " + error);
                    return;
                }
                trowel.session(player).takeClipboard(clipboard);
                String entities = clipboard.entities().isEmpty() ? "" : ", " + clipboard.entities().size() + " entities";
                Chat.info(player, "Imported: ", name + " " + clipboard.size() + entities + " (also in your clipboard)");
                info(player, library.find(name));
            });
        }, error -> {
            shown.cancel();
            Chat.error(player, "Import: " + error);
        });
    }

    /**
     * A subtitle with the time spent, for the steps that run off the main thread without a known
     * total (writing, reading, converting a schematic), until the returned task is cancelled.
     */
    private BukkitTask waiting(Player player, String label) {
        long started = System.nanoTime();
        return Bukkit.getScheduler().runTaskTimer(trowel.plugin(), () -> {
            if (player.isOnline()) {
                Engine.subtitle(player, String.format(Locale.ROOT, "%s... (%.0f s)", label,
                        (System.nanoTime() - started) / 1e9), NamedTextColor.AQUA, 25);
            }
        }, 4L, 10L);
    }

    private void list(Player player, String query) {
        int page = 1;
        String search = query;
        try {
            page = Math.max(1, Integer.parseInt(query));
            search = "";
        } catch (NumberFormatException ignored) {
            // A single word: it is a search.
        }
        List<SchematicLibrary.Entry> entries = trowel.library().list(player.getUniqueId(), search);
        if (entries.isEmpty()) {
            Chat.info(player, search.isEmpty() ? "The library is empty: //copy then //schem save <name>."
                    : "No schematic matches '" + search + "'.");
            return;
        }
        int pages = (entries.size() + PAGE - 1) / PAGE;
        page = Math.min(page, pages);
        Chat.info(player, "Library (" + entries.size() + ", page " + page + "/" + pages + "): hover for the thumbnail, click to load.");
        for (SchematicLibrary.Entry e : entries.subList((page - 1) * PAGE, Math.min(entries.size(), page * PAGE))) {
            player.sendMessage(Component.text("  " + e.name(), NamedTextColor.GOLD)
                    .clickEvent(ClickEvent.runCommand("/trowel schem load " + e.name()))
                    .hoverEvent(HoverEvent.showText(SchematicLibrary.render(e.thumbnail())
                            .append(Component.newline())
                            .append(Component.text(e.size() + ", " + e.blocks() + " blocks, by " + e.authorName(),
                                    NamedTextColor.GRAY))))
                    .append(Component.text(" " + e.size() + " by " + e.authorName() + (e.shared() ? "" : " (private)"),
                            NamedTextColor.GRAY)));
        }
        if (page < pages) {
            player.sendMessage(Component.text("  next page", NamedTextColor.AQUA)
                    .clickEvent(ClickEvent.runCommand("/trowel schem list " + (page + 1))));
        }
    }

    private void info(Player player, SchematicLibrary.Entry e) {
        if (e == null) {
            return;
        }
        player.sendMessage(SchematicLibrary.render(e.thumbnail()));
        Chat.info(player, e.name() + ": ", e.size() + ", " + e.blocks() + " blocks, by " + e.authorName()
                + (e.shared() ? ", shared" : ", private"));
        player.sendMessage(Component.text("  [load]", NamedTextColor.AQUA)
                .clickEvent(ClickEvent.runCommand("/trowel schem load " + e.name()))
                .append(Component.text(" [.schem]", NamedTextColor.AQUA)
                        .clickEvent(ClickEvent.runCommand("/trowel schem download " + e.name() + " schem")))
                .append(Component.text(" [.litematic]", NamedTextColor.AQUA)
                        .clickEvent(ClickEvent.runCommand("/trowel schem download " + e.name() + " litematic")))
                .append(Component.text(" [raw]", NamedTextColor.GRAY)
                        .clickEvent(ClickEvent.runCommand("/trowel schem download " + e.name() + " raw"))));
    }

    // -------------------------------------------------------- patterns, masks

    private void named(Player player, String[] args, PaletteStore store, String what, boolean pattern) {
        String sub = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        Map<String, String> mine = store.of(player.getUniqueId());
        switch (sub) {
            case "save" -> {
                String name = Commands.need(args, 1, "//" + (pattern ? "pattern" : "mask") + " save <name> <" + what + ">")
                        .toLowerCase(Locale.ROOT);
                if (!name.matches("[a-z][a-z0-9_]{0,23}")) {
                    throw new IllegalArgumentException("Name: a letter then letters, digits and _, 24 at most.");
                }
                String value = Commands.join(args, 2);
                if (value.isBlank()) {
                    throw new IllegalArgumentException("Write the " + what + " after the name.");
                }
                if (pattern) {
                    Patterns.parse(Patterns.expand(trowel.expandPattern(player.getUniqueId(), value), player),
                            trowel.host().markers());
                } else {
                    Masks.parse(trowel.expandMask(player.getUniqueId(), value), trowel.host().markers());
                }
                store.put(player.getUniqueId(), name, value);
                Chat.info(player, (pattern ? "Pattern" : "Mask") + " saved: ", "@" + name);
            }
            case "delete", "remove" -> {
                if (!store.remove(player.getUniqueId(), Commands.need(args, 1, "//... delete <name>"))) {
                    throw new IllegalArgumentException("You have no " + what + " with that name.");
                }
                Chat.info(player, (pattern ? "Pattern" : "Mask") + " deleted.");
            }
            case "show" -> {
                String value = mine.get(Commands.need(args, 1, "//... show <name>").toLowerCase(Locale.ROOT));
                if (value == null) {
                    throw new IllegalArgumentException("You have no " + what + " with that name.");
                }
                player.sendMessage(Chat.suggest(value, "click: type"));
            }
            default -> {
                if (mine.isEmpty()) {
                    Chat.info(player, "No saved " + what + ": //" + (pattern ? "pattern" : "mask")
                            + " save <name> <" + what + ">, then @name.");
                    return;
                }
                Chat.info(player, "Your " + what + "s (click: type @name):");
                mine.forEach((name, value) -> player.sendMessage(Component.text("  @" + name, NamedTextColor.GOLD)
                        .clickEvent(ClickEvent.suggestCommand("@" + name))
                        .append(Component.text(" " + value, NamedTextColor.GRAY))));
            }
        }
    }

    private void formula(Player player, String[] args) {
        String sub = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        PaletteStore store = trowel.formulas();
        Map<String, String> mine = store.of(player.getUniqueId());
        switch (sub) {
            case "save" -> {
                String name = Commands.need(args, 1, "//formula save <name> <text>").toLowerCase(Locale.ROOT);
                if (!name.matches("[a-z][a-z0-9_]{0,23}")) {
                    throw new IllegalArgumentException("Name: a letter then letters, digits and _, 24 at most.");
                }
                String value = Commands.join(args, 2);
                if (value.isBlank()) {
                    throw new IllegalArgumentException("Write the formula after the name.");
                }
                store.put(player.getUniqueId(), name, value);
                Chat.info(player, "Formula saved: ", "$" + name);
            }
            case "delete", "remove" -> {
                if (!store.remove(player.getUniqueId(), Commands.need(args, 1, "//formula delete <name>"))) {
                    throw new IllegalArgumentException("You have no formula with that name.");
                }
                Chat.info(player, "Formula deleted.");
            }
            case "show" -> {
                String name = Commands.need(args, 1, "//formula show <name>").toLowerCase(Locale.ROOT);
                String value = mine.getOrDefault(name, PaletteStore.FORMULAS.get(name));
                if (value == null) {
                    throw new IllegalArgumentException("No formula with that name.");
                }
                player.sendMessage(Chat.suggest(value, "click: type"));
            }
            default -> {
                Chat.info(player, "Formulas (click: type $name):");
                Map<String, String> all = new java.util.TreeMap<>(PaletteStore.FORMULAS);
                all.putAll(mine);
                all.forEach((name, value) -> player.sendMessage(Component.text("  $" + name,
                                mine.containsKey(name) ? NamedTextColor.GOLD : NamedTextColor.YELLOW)
                        .clickEvent(ClickEvent.suggestCommand("$" + name))
                        .append(Component.text(" " + value, NamedTextColor.GRAY))));
                Chat.hint(player, "Terrain: alps, rolling, terraces, crackle. //poly shape 24 12: petals, blob, egg. "
                        + "//spline expr <pattern> 4: ribbed, twisted.");
            }
        }
    }

    private Commands.Completer namedCompleter(boolean pattern) {
        return (player, args) -> {
            if (args.length == 1) {
                return Commands.filter(List.of("save", "list", "show", "delete"), args[0]);
            }
            PaletteStore store = pattern ? trowel.patterns() : trowel.masks();
            if (args.length == 2 && !args[0].equalsIgnoreCase("save")) {
                return Commands.filter(new ArrayList<>(store.of(player.getUniqueId()).keySet()), args[1]);
            }
            if (args.length >= 3 && args[0].equalsIgnoreCase("save")) {
                return pattern ? c.completePattern(args[args.length - 1]) : c.completeMask(args[args.length - 1]);
            }
            return List.of();
        };
    }

    // ----------------------------------------------------------------- history

    private void history(Player player, String[] args) {
        List<Batch> list = trowel.engine().history(player);
        int onDisk = trowel.engine().diskDepth(player);
        if (list.isEmpty()) {
            Chat.info(player, onDisk == 0 ? "The history is empty."
                    : "Nothing in memory; " + onDisk + " older operation(s) on disk: //undo brings them back one by one.");
            return;
        }
        int page = args.length > 0 ? Commands.integer(args[0], 1, 100, "Page") : 1;
        int pages = (list.size() + PAGE - 1) / PAGE;
        page = Math.min(page, pages);
        Chat.info(player, "History (" + list.size() + ", page " + page + "/" + pages + "):");
        long now = System.currentTimeMillis();
        for (int i = (page - 1) * PAGE; i < Math.min(list.size(), page * PAGE); i++) {
            Batch batch = list.get(i);
            int n = i + 1;
            boolean here = batch.world().equals(player.getWorld().getUID());
            player.sendMessage(Component.text("  " + n + ". ", NamedTextColor.DARK_GRAY)
                    .append(Component.text(batch.label(), here ? NamedTextColor.WHITE : NamedTextColor.GRAY))
                    .append(Component.text(" " + Progress.blocks(batch.size()) + ", " + age(now - batch.createdAt())
                            + (here ? "" : " (other world)"), NamedTextColor.GRAY))
                    .append(Component.text(" [up to here]", NamedTextColor.AQUA)
                            .clickEvent(ClickEvent.runCommand("/trowel undo " + n))
                            .hoverEvent(HoverEvent.showText(Component.text("Undoes the last " + n + " operations"))))
                    .append(Component.text(" [only this one]", NamedTextColor.GOLD)
                            .clickEvent(ClickEvent.runCommand("/trowel undo only " + n))
                            .hoverEvent(HoverEvent.showText(Component.text(
                                    "Undoes only this one: blocks touched since then stay as they are")))));
        }
        if (page < pages) {
            player.sendMessage(Component.text("  next page", NamedTextColor.AQUA)
                    .clickEvent(ClickEvent.runCommand("/trowel history " + (page + 1))));
        }
        if (onDisk > 0) {
            Chat.hint(player, onDisk + " older operation(s) on disk: //undo reaches them once these are undone.");
        }
        Chat.hint(player, "//undo sel [n]: only inside the selection. //undo brush: the last gesture of the brush in hand.");
    }

    static String age(long millis) {
        long seconds = millis / 1000;
        if (seconds < 60) {
            return seconds + " s ago";
        }
        if (seconds < 3600) {
            return seconds / 60 + " min ago";
        }
        return seconds / 3600 + " h ago";
    }

    /** {@code //undo [n]}, {@code //undo only <n>}, {@code //undo sel [n]}, {@code //undo brush}. */
    void undo(Player player, String[] args) {
        if (args.length == 0) {
            trowel.engine().undo(player, 1);
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "only" -> trowel.engine().undoOnly(player,
                    Commands.integer(Commands.need(args, 1, "//undo only <n>"), 1, 1000, "Number"));
            case "sel", "selection" -> {
                Box box = c.selection(player);
                trowel.engine().undoInside(player, box, args.length > 1 ? Commands.integer(args[1], 1, 1000, "Count") : 1);
            }
            case "brush" -> {
                BrushSettings held = trowel.items().brushOf(player.getInventory().getItemInMainHand());
                if (held == null) {
                    throw new IllegalArgumentException("Hold the brush to undo.");
                }
                trowel.engine().undoStroke(player, "brush:" + player.getInventory().getHeldItemSlot() + ":"
                        + held.type().id());
            }
            default -> trowel.engine().undo(player, Commands.integer(args[0], 1, 100, "Count"));
        }
    }
}
