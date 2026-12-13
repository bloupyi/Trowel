package com.stackmc.trowel;

import com.stackmc.trowel.api.Box;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Who did what, where, and how many blocks: one file a day in {@code audit/}, apart from the
 * server log.
 *
 * <p>Lines are built on the caller's thread and written by a thread of their own: the tick never
 * waits on the disk.</p>
 *
 * <pre>2026-12-13 11:05:02 bloup 1b2c... edit "Set" world=world box=1,64,2..10,70,8 blocks=540</pre>
 */
public final class AuditLog {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Path dir;
    private final ZoneId zone;
    private final Logger logger;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Trowel audit");
        thread.setDaemon(true);
        return thread;
    });
    private LocalDate day;
    private BufferedWriter out;
    private boolean failed;

    public AuditLog(Path dir, ZoneId zone, Logger logger) {
        this.dir = dir;
        this.zone = zone;
        this.logger = logger;
    }

    /** A Trowel command as typed, with where the player stood. */
    public void command(Player player, String text) {
        log(player, "command " + quote(text) + " at=" + where(player.getLocation()));
    }

    /**
     * Blocks changed by an operation, an undo or a redo.
     *
     * @param action {@code edit}, {@code undo} or {@code redo}
     * @param tool   the brush or tool that did it, or {@code null} for a command
     */
    public void change(Player player, String action, String label, String tool, World world, Box box, int blocks,
                       boolean cancelled) {
        log(player, action + " " + quote(label)
                + (tool == null ? "" : " tool=" + tool)
                + " world=" + world.getName()
                + (box == null ? "" : " box=" + box.minX() + "," + box.minY() + "," + box.minZ()
                + ".." + box.maxX() + "," + box.maxY() + "," + box.maxZ())
                + " blocks=" + blocks
                + (cancelled ? " cancelled" : ""));
    }

    private void log(Player player, String what) {
        write(Instant.now(), player.getName() + " " + player.getUniqueId() + " " + what);
    }

    void write(Instant when, String line) {
        try {
            writer.execute(() -> append(LocalDateTime.ofInstant(when, zone), line));
        } catch (RejectedExecutionException closed) {
            // After close: the plugin is stopping, nothing more is recorded.
        }
    }

    /** Writes what is queued, then closes the file. */
    public void close() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(5, TimeUnit.SECONDS)) {
                logger.warning("Audit log: some lines could not be written in time.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        closeFile();
    }

    private void append(LocalDateTime time, String line) {
        try {
            LocalDate today = time.toLocalDate();
            if (!today.equals(day)) {
                closeFile();
                Files.createDirectories(dir);
                out = Files.newBufferedWriter(dir.resolve(today + ".log"), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                day = today;
            }
            out.write(TIME.format(time) + " " + line);
            out.newLine();
            out.flush();
            failed = false;
        } catch (IOException e) {
            if (!failed) {
                logger.log(Level.WARNING, "Audit log: could not write to " + dir, e);
            }
            failed = true;
            closeFile();
        }
    }

    private void closeFile() {
        if (out != null) {
            try {
                out.close();
            } catch (IOException ignored) {
                // Already reported by the write that failed, if any.
            }
        }
        out = null;
        day = null;
    }

    private static String where(Location at) {
        return at.getWorld().getName() + "," + at.getBlockX() + "," + at.getBlockY() + "," + at.getBlockZ();
    }

    /** Between quotes, on one line: a typed command cannot forge another entry. */
    static String quote(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }
}
