package com.stackmc.trowel;

import com.moulberry.axiom.AxiomConstants;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;

/**
 * Trowel's limits, read from {@code config.yml}.
 *
 * <p>They all serve the same purpose: an operation must never freeze the server or fill its
 * memory. Computing happens off the main thread, placing blocks does not: it is spread out.</p>
 *
 * @param maxBlocks       blocks an operation may change, without a {@code trowel.limit.<n>}
 * @param blocksPerTick   blocks placed per tick
 * @param undoSteps       undoable operations kept per player
 * @param sessionKeepMinutes minutes a player's session (history, clipboard, selection) outlives a disconnect
 * @param maxChunks       chunks an operation may read, without a {@code trowel.limit.chunks.<n>}
 * @param hardMaxBlocks   blocks no permission goes past, bypass included
 * @param hardMaxChunks   chunks no permission goes past, bypass included
 * @param maxCopyBlocks   blocks a copy may read (//copy, //schem save, import), without a {@code trowel.limit.copy.<n>}
 * @param hardMaxCopyBlocks blocks no permission lets a copy go past, bypass included
 * @param reach           reach of the wand and brushes, in blocks
 * @param maxBrushSize    largest brush radius
 * @param strokeTicks     two brush strokes closer than this are undone together
 * @param axiomEnabled     Axiom active wherever Trowel is
 * @param axiomProtocolVersion    Axiom API version expected from the mod
 * @param axiomUnsupportedVersion kick, warn or ignore a mod on another API version
 * @param axiomPermissions Axiom permissions granted while the player may build
 * @param downloadPort    port of the schematic download server, 0: off
 * @param downloadUrl     public address of that server, empty: the server's own
 * @param diskUndoSteps   older undoable operations kept on disk per player, beyond {@code undoSteps}; 0: none
 */
public record TrowelSettings(int maxBlocks, int blocksPerTick, int undoSteps, int sessionKeepMinutes, int maxChunks,
                              int hardMaxBlocks, int hardMaxChunks, int maxCopyBlocks, int hardMaxCopyBlocks,
                              int reach, int maxBrushSize, int strokeTicks, Material wandMaterial,
                              boolean axiomEnabled, List<String> axiomPermissions, int axiomProtocolVersion,
                              String axiomUnsupportedVersion, int downloadPort,
                              String downloadUrl, int diskUndoSteps,
                              int computeThreads, boolean sharedBudget, boolean slowdown, double slowdownStartMspt,
                              double slowdownFullMspt, int slowdownMinPercent) {

    public static TrowelSettings load(JavaPlugin plugin) {
        plugin.saveDefaultConfig();
        plugin.reloadConfig();
        FileConfiguration yaml = plugin.getConfig();
        Material wand = Material.matchMaterial(yaml.getString("wand.material", "WOODEN_AXE"));
        int hardBlocks = clamp(yaml.getInt("limits.hard-max-blocks", 5_000_000), 64, 50_000_000);
        int hardChunks = clamp(yaml.getInt("limits.hard-max-chunks", 16_384), 1, 65_536);
        int hardCopy = clamp(yaml.getInt("limits.hard-max-copy-blocks", 50_000_000), 64, 500_000_000);
        double start = Math.max(1, Math.min(999, yaml.getDouble("performance.lag-slowdown.start-mspt", 30)));
        return new TrowelSettings(
                clamp(yaml.getInt("limits.max-blocks", 50_000), 64, hardBlocks),
                clamp(yaml.isSet("performance.blocks-per-tick") ? yaml.getInt("performance.blocks-per-tick")
                        : yaml.getInt("limits.blocks-per-tick", 8_192), 64, 200_000),
                clamp(yaml.getInt("limits.undo-steps", 25), 1, 200),
                clamp(yaml.getInt("limits.session-keep-minutes", 15), 0, 1440),
                clamp(yaml.getInt("limits.max-chunks", 1_024), 1, hardChunks),
                hardBlocks,
                hardChunks,
                clamp(yaml.getInt("limits.max-copy-blocks", 5_000_000), 64, hardCopy),
                hardCopy,
                clamp(yaml.getInt("tools.reach", 160), 8, 512),
                clamp(yaml.getInt("tools.max-brush-size", 64), 1, 64),
                clamp(yaml.getInt("tools.stroke-ticks", 30), 0, 400),
                wand == null || wand.isBlock() ? Material.WOODEN_AXE : wand,
                yaml.getBoolean("axiom.enabled", true),
                yaml.isList("axiom.permission") ? List.copyOf(yaml.getStringList("axiom.permission"))
                        : List.of(yaml.getString("axiom.permission", "axiom.default")),
                clamp(yaml.getInt("axiom.protocol-version", AxiomConstants.API_VERSION), 1, 1000),
                unsupported(yaml.getString("axiom.unsupported-version", "warn")),
                clamp(yaml.getInt("download.port", 8125), 0, 65535),
                yaml.getString("download.url", ""),
                clamp(yaml.getInt("limits.disk-undo-steps", 200), 0, 5000),
                clamp(yaml.getInt("performance.compute-threads", 0), 0, 64),
                yaml.getBoolean("performance.shared-budget", true),
                yaml.getBoolean("performance.lag-slowdown.enabled", true),
                start,
                Math.max(start + 1, Math.min(1000, yaml.getDouble("performance.lag-slowdown.full-mspt", 48))),
                clamp(yaml.getInt("performance.lag-slowdown.min-percent", 10), 1, 100));
    }

    /** Compute threads: the configured count, or all cores but two when 0. */
    public int threads() {
        return computeThreads > 0 ? computeThreads : Math.max(1, Runtime.getRuntime().availableProcessors() - 2);
    }

    /** Raises the limits to {@code hard-max-blocks}, {@code hard-max-chunks} and {@code hard-max-copy-blocks}. */
    public static final String BYPASS_LIMIT = "trowel.bypass.limit";
    /** {@code trowel.limit.200000}: blocks an operation may change. */
    public static final String BLOCK_LIMIT = "trowel.limit.";
    /** {@code trowel.limit.chunks.4096}: chunks an operation may read. */
    public static final String CHUNK_LIMIT = "trowel.limit.chunks.";
    /** {@code trowel.limit.copy.20000000}: blocks a copy may read. */
    public static final String COPY_LIMIT = "trowel.limit.copy.";

    /** The highest {@code trowel.limit.<n>} granted, else {@code max-blocks}; never past the hard cap. */
    public int maxBlocks(Permissible who) {
        return limit(who, BLOCK_LIMIT, maxBlocks, hardMaxBlocks);
    }

    /** Copying only reads: it changes nothing and keeps no undo, so its limit is its own, far higher. */
    public int maxCopyBlocks(Permissible who) {
        return limit(who, COPY_LIMIT, maxCopyBlocks, hardMaxCopyBlocks);
    }

    public int maxChunks(Permissible who) {
        return limit(who, CHUNK_LIMIT, maxChunks, hardMaxChunks);
    }

    private static int limit(Permissible who, String prefix, int fallback, int hard) {
        if (who.hasPermission(BYPASS_LIMIT)) {
            return hard;
        }
        long best = -1;
        for (PermissionAttachmentInfo info : who.getEffectivePermissions()) {
            long value = granted(info.getPermission(), info.getValue(), prefix);
            best = Math.max(best, value);
        }
        return (int) Math.min(hard, best < 0 ? fallback : best);
    }

    /** The number of {@code prefix<n>} if granted, else -1. */
    static long granted(String permission, boolean value, String prefix) {
        if (!value || !permission.startsWith(prefix)) {
            return -1;
        }
        String tail = permission.substring(prefix.length());
        if (tail.isEmpty() || tail.length() > 12 || !tail.chars().allMatch(Character::isDigit)) {
            return -1;
        }
        return Long.parseLong(tail);
    }

    private static String unsupported(String value) {
        return value != null && List.of("kick", "warn", "ignore").contains(value.toLowerCase()) ? value.toLowerCase() : "warn";
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
