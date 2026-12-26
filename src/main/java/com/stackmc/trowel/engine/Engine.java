package com.stackmc.trowel.engine;

import com.stackmc.trowel.Chat;
import com.stackmc.trowel.Session;
import com.stackmc.trowel.Trowel;
import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.api.MarkerSupport;
import com.stackmc.trowel.api.Keys;
import com.stackmc.trowel.geom.Region;
import com.stackmc.trowel.pattern.Mask;
import com.stackmc.trowel.pattern.Masks;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.logging.Level;

/**
 * The engine: compute off the main thread, place in small batches, and be able to go back.
 *
 * <p>An operation runs in three steps. On the main thread, the chunks it reads are frozen
 * ({@link ChunkSnapshot}) with the marker settings. Computing then happens on another thread,
 * touching nothing: it returns the list of what to place. Finally, back on the main thread,
 * blocks are placed a few thousand per tick, and the previous state is kept for undo.</p>
 *
 * <p>The safeguards (buildable area, global mask, marker protection, size limit) live in the
 * batch itself, from computing on. Whatever happens while placing, the player is never left
 * stuck on "an operation is already running".</p>
 */
public final class Engine {

    private final Trowel trowel;
    /**
     * Where operations compute. Bounded: ten builders running heavy operations at once wait their
     * turn instead of taking every core from the server, and two cores stay for the server itself.
     */
    private final java.util.concurrent.ThreadPoolExecutor workers;
    /** Operations handed to {@link #workers} that have not started yet, oldest first. */
    private final Queue<Progress> waiting = new ConcurrentLinkedQueue<>();

    public Engine(Trowel trowel) {
        this.trowel = trowel;
        AtomicInteger count = new AtomicInteger();
        int threads = trowel.settings().threads();
        this.workers = (java.util.concurrent.ThreadPoolExecutor) Executors.newFixedThreadPool(threads, task -> {
            Thread thread = new Thread(task, "Trowel compute " + count.incrementAndGet());
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        });
    }

    /** Applies a new {@code performance.compute-threads} without a restart. */
    public void threads(int threads) {
        if (threads > workers.getMaximumPoolSize()) {
            workers.setMaximumPoolSize(threads);
            workers.setCorePoolSize(threads);
        } else {
            workers.setCorePoolSize(threads);
            workers.setMaximumPoolSize(threads);
        }
    }

    /** Once the player is free, runs the brush stroke that waited, if any. */
    private void afterIdle(Player player, Session session) {
        if (session.getPendingStroke() == null) {
            return;
        }
        Bukkit.getScheduler().runTask(trowel.plugin(), () -> {
            Job pending = session.getPendingStroke();
            if (pending == null || session.isBusy()) {
                return;
            }
            session.setPendingStroke(null);
            if (player.isOnline() && player.getWorld().equals(pending.world())) {
                submit(player, pending);
            }
        });
    }

    /** Stops computing: operations under way are dropped, nothing they computed is placed. */
    public void shutdown() {
        workers.shutdownNow();
        placing.clear();
        if (placer != null) {
            placer.cancel();
            placer = null;
        }
        waiting.clear();
    }

    /** Computes off the main thread once a worker is free; until then the subtitle shows the place in line. */
    private void enqueue(Progress progress, Runnable task) {
        waiting.add(progress);
        workers.execute(() -> {
            waiting.remove(progress);
            task.run();
        });
    }

    /** 1 for the next operation to start, 0 if it is not waiting. */
    private int place(Progress progress) {
        int place = 1;
        for (Progress other : waiting) {
            if (other == progress) {
                return place;
            }
            place++;
        }
        return 0;
    }

    /** {@code waiting (2nd in line)}. */
    static String inLine(int place) {
        int last = place % 10;
        String suffix = place % 100 / 10 == 1 || last == 0 || last > 3 ? "th" : last == 1 ? "st" : last == 2 ? "nd" : "rd";
        return "waiting (" + place + suffix + " in line)";
    }

    @FunctionalInterface
    public interface Compute {
        ChangeSet run(EditContext context);
    }

    /**
     * An operation to run.
     *
     * @param reads   what it needs to read; blocks placed outside of it are not protected
     * @param protect {@code true}: does not replace a marker (unless the player allowed it)
     * @param stroke  a brush stroke: silent, and merged with the neighbouring strokes of the same gesture
     */
    public record Job(String label, World world, Box reads, Compute compute, boolean protect, String stroke,
                      Consumer<Integer> then, Mask clip) {

        public static Job of(String label, World world, Box reads, Compute compute) {
            return new Job(label, world, reads, compute, true, null, null, null);
        }

        /** Markers are part of what is placed: copy, move, undo. */
        public Job unprotected() {
            return new Job(label, world, reads, compute, false, stroke, then, clip);
        }

        public Job stroke(String key) {
            return new Job(label, world, reads, compute, protect, key, then, clip);
        }

        public Job then(Consumer<Integer> next) {
            return new Job(label, world, reads, compute, protect, stroke, next, clip);
        }

        /** Places nothing outside this mask: the polygon of a polygonal selection. */
        public Job clip(Mask mask) {
            return new Job(label, world, reads, compute, protect, stroke, then, mask);
        }
    }

    // --------------------------------------------------------------------- run

    public void submit(Player player, Job job) {
        Session session = trowel.session(player);
        if (session.isBusy()) {
            if (job.stroke() == null) {
                Chat.error(player, "An operation is already running.");
            } else {
                // The latest stroke waits for the running one, instead of being dropped.
                session.setPendingStroke(job);
            }
            return;
        }

        Mask global = null;
        if (session.getGlobalMask() != null) {
            try {
                global = Masks.parse(trowel.expandMask(player.getUniqueId(), session.getGlobalMask()),
                        trowel.host().markers());
            } catch (IllegalArgumentException e) {
                Chat.error(player, "Global mask: " + e.getMessage());
                return;
            }
        }

        Box reads = area(player, job.world(), job.reads());
        if (reads == NOWHERE) {
            return;
        }
        boolean protect = job.protect() && !session.isEditMarkers();
        boolean quiet = job.stroke() != null;
        Progress progress = new Progress();
        session.setBusy(true);
        session.setRunning(progress);
        BukkitTask ticker = quiet ? null : showProgress(player, session, job.label(), progress);
        Mask filter = job.clip() == null ? global : global == null ? job.clip() : global.and(job.clip());
        capture(player, job.world(), reads, protect, filter, progress, context -> {
            progress.phase("waiting for a free worker", 0);
            enqueue(progress, () -> {
                ChangeSet changes;
                try {
                    progress.phase("computing", 0);
                    changes = job.compute().run(context);
                } catch (Throwable e) {
                    Bukkit.getScheduler().runTask(trowel.plugin(), () -> {
                        stop(ticker);
                        abort(player, session, job.label(), e, quiet);
                    });
                    return;
                }
                Bukkit.getScheduler().runTask(trowel.plugin(), () -> {
                    stop(ticker);
                    try {
                        apply(player, session, job, changes, context.progress());
                    } catch (Throwable e) {
                        abort(player, session, job.label(), e, quiet);
                    }
                });
            });
        }, e -> {
            stop(ticker);
            abort(player, session, job.label(), e, quiet);
        });
    }

    /**
     * The subtitle showing computing progress, refreshed every quarter second. It only shows
     * after a fifth of a second: a quick operation does not flicker.
     */
    private BukkitTask showProgress(Player player, Session session, String label, Progress progress) {
        return new BukkitRunnable() {
            @Override
            public void run() {
                if (!player.isOnline() || !session.isBusy() || session.getRunning() != progress) {
                    cancel();
                    return;
                }
                int place = place(progress);
                subtitle(player, label + ": " + (place > 0 ? inLine(place) : progress.describe()),
                        NamedTextColor.AQUA, 25);
            }
        }.runTaskTimer(trowel.plugin(), 4L, 5L);
    }

    private static void stop(BukkitTask task) {
        if (task != null) {
            task.cancel();
        }
    }

    /** A subtitle alone: the empty title does not hide the screen. */
    public static void subtitle(Player player, String text, NamedTextColor color, int stay) {
        player.showTitle(Title.title(Component.empty(), Component.text(text, color), 0, stay, 6));
    }

    /** Stops the player's running operation: computing at once, placing at the next tick. */
    public boolean cancel(Player player) {
        Progress running = trowel.session(player).getRunning();
        if (running == null || !trowel.session(player).isBusy()) {
            return false;
        }
        running.cancel();
        return true;
    }

    /** A read without placing anything: copy, count. */
    public <T> void read(Player player, World world, Box box, String label, Function<EditContext, T> compute,
                         Consumer<T> then) {
        Session session = trowel.session(player);
        if (session.isBusy()) {
            Chat.error(player, "An operation is already running.");
            return;
        }
        Box reads = area(player, world, box);
        if (reads == NOWHERE) {
            return;
        }
        Progress progress = new Progress();
        session.setBusy(true);
        session.setRunning(progress);
        BukkitTask ticker = showProgress(player, session, label, progress);
        capture(player, world, reads, false, null, progress, context -> {
            progress.phase("waiting for a free worker", 0);
            enqueue(progress, () -> {
                T result;
                try {
                    progress.phase("reading", 0);
                    result = compute.apply(context);
                } catch (Throwable e) {
                    Bukkit.getScheduler().runTask(trowel.plugin(), () -> {
                        stop(ticker);
                        abort(player, session, label, e, false);
                    });
                    return;
                }
                Bukkit.getScheduler().runTask(trowel.plugin(), () -> {
                    stop(ticker);
                    session.setBusy(false);
                    afterIdle(player, session);
                    session.setRunning(null);
                    try {
                        then.accept(result);
                    } catch (Throwable e) {
                        abort(player, session, label, e);
                    }
                });
            });
        }, e -> {
            stop(ticker);
            abort(player, session, label, e, false);
        });
    }

    private void abort(Player player, Session session, String label, Throwable e) {
        abort(player, session, label, e, false);
    }

    /**
     * Frees the player and says why; an unexpected error also goes to the console. A brush
     * stroke says it in the action bar: a refused stroke on every click would flood the chat.
     */
    private void abort(Player player, Session session, String label, Throwable e, boolean quiet) {
        session.setBusy(false);
        afterIdle(player, session);
        session.setRunning(null);
        if (!player.isOnline()) {
            return;
        }
        if (e instanceof Progress.Cancelled) {
            if (!quiet) {
                subtitle(player, label + ": cancelled", NamedTextColor.GOLD, 30);
                Chat.info(player, label + ": cancelled, nothing was placed.");
            }
            return;
        }
        if (!(e instanceof IllegalArgumentException)) {
            trowel.plugin().getLogger().log(Level.WARNING, label + " failed", e);
        }
        String message = label + ": " + reason(e);
        if (quiet) {
            Chat.bar(player, message, NamedTextColor.RED);
        } else {
            subtitle(player, label + ": failed", NamedTextColor.RED, 40);
            Chat.error(player, message);
        }
    }

    private static String reason(Throwable e) {
        if (e instanceof OutOfMemoryError) {
            return "not enough memory for such a large area. Shrink the selection or the radius.";
        }
        if (e instanceof StackOverflowError) {
            return "computation too deep (recursive expression or pattern?).";
        }
        if (e instanceof IllegalArgumentException && e.getMessage() != null) {
            return e.getMessage();
        }
        return "internal error (" + e.getClass().getSimpleName()
                + (e.getMessage() == null ? "" : ": " + e.getMessage()) + "), nothing was placed.";
    }

    /** Returned by {@link #area} when the operation must not run (a message was sent). */
    private static final Box NOWHERE = new Box(0, 0, 0, 0, 0, 0);

    /**
     * What the operation will read: cropped to the buildable area, and grown by the margin the
     * algorithms look at. {@code null}: it reads nothing; {@link #NOWHERE}, with a message: too big
     * or entirely outside.
     */
    private Box area(Player player, World world, Box reads) {
        if (reads == null) {
            return null;
        }
        Box bounds = trowel.host().bounds(player, world);
        if (bounds != null) {
            // Nothing to read far from the buildable area: nothing would be placed, and reading loads chunks.
            reads = reads.intersect(bounds.grow(4));
            if (reads == null) {
                Chat.error(player, "It is entirely outside the buildable area.");
                return NOWHERE;
            }
        }
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight() - 1;
        Box box = reads.grow(2).withY(Math.max(minY, reads.minY() - 2), Math.min(maxY, reads.maxY() + 2));
        long count = (long) ((box.maxX() >> 4) - (box.minX() >> 4) + 1) * ((box.maxZ() >> 4) - (box.minZ() >> 4) + 1);
        if (count > trowel.settings().maxChunks(player)) {
            Chat.error(player, "Area too large: " + count + " chunks to read, the maximum is "
                    + trowel.settings().maxChunks(player) + ".");
            return NOWHERE;
        }
        return box;
    }

    /**
     * Freezes what the operation will read, then hands it to {@code ready} on the main thread.
     *
     * <p>Chunks are loaded asynchronously and frozen one by one as they arrive: a large area never
     * holds the server while its chunks load or generate. Cancelling stops the wait.</p>
     */
    private void capture(Player player, World world, Box box, boolean protect, Mask global, Progress progress,
                         Consumer<EditContext> ready, Consumer<Throwable> failed) {
        Long2ObjectOpenHashMap<ChunkSnapshot> chunks = new Long2ObjectOpenHashMap<>();
        Long2ObjectOpenHashMap<BlockState> tiles = new Long2ObjectOpenHashMap<>();
        if (box == null) {
            finishCapture(player, world, null, chunks, tiles, protect, global, progress, ready, failed);
            return;
        }
        java.util.List<CompletableFuture<Void>> loads = new java.util.ArrayList<>();
        for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
            for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
                long key = Views.chunkKey(cx, cz);
                loads.add(world.getChunkAtAsync(cx, cz).thenAcceptAsync(chunk -> {
                    if (!progress.cancelled()) {
                        chunks.put(key, chunk.getChunkSnapshot(false, true, false));
                        for (BlockState state : chunk.getTileEntities(block -> box.contains(block.getX(), block.getY(),
                                block.getZ()), true)) {
                            tiles.put(Keys.pack(state.getX(), state.getY(), state.getZ()), state);
                        }
                    }
                }, this::onMain));
            }
        }
        progress.phase("loading " + loads.size() + " chunks", 0);
        CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).whenComplete((done, error) -> onMain(() -> {
            if (error != null) {
                failed.accept(error instanceof java.util.concurrent.CompletionException && error.getCause() != null
                        ? error.getCause() : error);
            } else if (progress.cancelled()) {
                failed.accept(new Progress.Cancelled());
            } else if (Bukkit.getWorld(world.getUID()) == null) {
                failed.accept(new IllegalArgumentException("the world was closed while loading."));
            } else {
                finishCapture(player, world, box, chunks, tiles, protect, global, progress, ready, failed);
            }
        }));
    }

    private void finishCapture(Player player, World world, Box box, Long2ObjectOpenHashMap<ChunkSnapshot> chunks,
                               Long2ObjectOpenHashMap<BlockState> tiles, boolean protect, Mask global,
                               Progress progress, Consumer<EditContext> ready, Consumer<Throwable> failed) {
        try {
            int minY = world.getMinHeight();
            int maxY = world.getMaxHeight() - 1;
            MarkerSupport markers = trowel.host().markers();
            Long2ObjectMap<Map<String, String>> params = box == null ? new Long2ObjectOpenHashMap<>()
                    : markers.within(world, box);
            LongOpenHashSet placed = new LongOpenHashSet();
            BlockView bare = Views.snapshot(chunks, minY, maxY, trowel.air(), LongSets.EMPTY_SET);
            for (long key : params.keySet().toLongArray()) {
                if (markers.isMarker(bare.type(Keys.x(key), Keys.y(key), Keys.z(key)))) {
                    placed.add(key);
                } else {
                    params.remove(key);
                }
            }
            BlockView view = Views.snapshot(chunks, minY, maxY, trowel.air(), placed);
            ChangeSet.Gate gate = !protect && global == null ? null : (x, y, z, data) -> {
                if (protect && view.marker(x, y, z) && view.type(x, y, z) != data.getMaterial()) {
                    return false;
                }
                return global == null || global.test(x, y, z, view);
            };
            ready.accept(new EditContext(view, params, markers, trowel.host().bounds(player, world),
                    trowel.settings().maxBlocks(player), gate, trowel.transforms(), trowel.air(), progress, tiles));
        } catch (Throwable e) {
            failed.accept(e);
        }
    }

    private void onMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(trowel.plugin(), task);
        }
    }

    // ------------------------------------------------------------------- place

    private void apply(Player player, Session session, Job job, ChangeSet changes, Progress progress) {
        World world = job.world();
        Batch run = new Batch(world.getUID(), job.stroke(), Bukkit.getCurrentTick(), job.label());
        LongArrayList keys = new LongArrayList(changes.blocks().keySet());
        write(player, world, keys, changes.blocks()::get, changes.tiles()::get, run,
                job.stroke() == null ? job.label() : null, progress,
                () -> finish(player, session, job, changes, run, progress.cancelled()),
                e -> abort(player, session, job.label(), e));
    }

    private void finish(Player player, Session session, Job job, ChangeSet changes, Batch run, boolean cancelled) {
        World world = job.world();
        boolean paramsChanged = writeParams(world, changes, run);
        if (!cancelled && !changes.biomes().isEmpty()) {
            changes.biomes().forEach((key, biome) -> {
                Biome before = world.getBiome(Keys.x(key), Keys.y(key), Keys.z(key));
                if (!before.equals(biome)) {
                    run.biomesBefore.put((long) key, before);
                    run.biomesAfter.put((long) key, biome);
                }
            });
            writeBiomes(world, run.biomesAfter);
        }
        if (!cancelled) {
            for (EntityCopy entity : changes.entities()) {
                UUID id = entity.spawn(world);
                if (id != null) {
                    run.entitiesAdded.add(new EntityCopy.Live(id, entity));
                }
            }
            for (EntityCopy.Live entity : changes.removals()) {
                org.bukkit.entity.Entity there = Bukkit.getEntity(entity.id());
                if (there != null) {
                    there.remove();
                    run.entitiesRemoved.add(entity);
                }
            }
        }
        session.setBusy(false);
        afterIdle(player, session);
        session.setRunning(null);

        if (run.isEmpty()) {
            if (job.stroke() == null && changes.outside() > 0) {
                Chat.error(player, job.label() + ": everything is outside the buildable area.");
            } else if (job.stroke() == null && changes.refused() > 0) {
                Chat.info(player, job.label() + ": nothing to change (" + changes.refused()
                        + " block(s) dropped by the global mask or marker protection).");
            } else if (job.stroke() == null) {
                Chat.info(player, job.label() + ": nothing to change.");
            }
            if (job.then() != null) {
                job.then().accept(0);
            }
            return;
        }

        trowel.host().changed(world, paramsChanged);
        record(session, run);

        int count = run.size();
        trowel.audit().change(player, "edit", job.label(), job.stroke(), world, run.bounds(), count, cancelled);
        if (job.stroke() == null) {
            String done = job.label() + ": " + Progress.blocks(count) + (cancelled ? " (cancelled while placing)" : "");
            subtitle(player, done, cancelled ? NamedTextColor.GOLD : NamedTextColor.GREEN, 30);
            int entities = run.entitiesAdded.size() + run.entitiesRemoved.size();
            Chat.info(player, job.label() + ": ", Progress.blocks(count) + (entities > 0 ? ", " + entities
                    + " entit" + (entities > 1 ? "ies" : "y") : "") + (cancelled
                    ? ", placing stopped by //cancel" : ""));
            if (changes.outside() > 0) {
                Chat.hint(player, changes.outside() + " block(s) outside the buildable area ignored.");
            }
            if (changes.refused() > 0) {
                Chat.hint(player, changes.refused() + " block(s) dropped by the global mask or marker "
                        + "protection (//markers).");
            }
            Chat.hint(player, "//undo to go back.");
            Box bounds = Batch.bounds(run.after.isEmpty() ? run.paramsAfter.keySet() : run.after.keySet());
            if (bounds != null) {
                trowel.hud().flash(player, world, bounds);
            }
        } else {
            Chat.bar(player, job.label() + ": " + count + " block" + (count > 1 ? "s" : ""), NamedTextColor.AQUA);
        }
        if (job.then() != null) {
            job.then().accept(count);
        }
    }

    /**
     * Brings markers in line with the placed blocks.
     *
     * <p>A covered marker disappears with its settings; a pasted or moved marker carries its
     * own; a marker replaced by the same block keeps them; a marker asked for by name becomes a
     * real marker. A block that merely has a marker's material stays a block.
     * {@code null}: no marker at that position.</p>
     */
    private boolean writeParams(World world, ChangeSet changes, Batch run) {
        MarkerSupport markers = trowel.host().markers();
        LongOpenHashSet touched = new LongOpenHashSet(run.after.keySet());
        touched.addAll(changes.params().keySet());
        touched.addAll(changes.named());
        boolean changed = false;
        for (long key : touched) {
            Block block = world.getBlockAt(Keys.x(key), Keys.y(key), Keys.z(key));
            BlockData wanted = changes.get(key);
            if (!run.after.containsKey(key) && wanted != null && !block.getBlockData().equals(wanted)) {
                continue;
            }
            Map<String, String> before = markers.read(world, key);
            Map<String, String> after;
            if (changes.params().containsKey(key)) {
                after = changes.params().get(key);
            } else if (before != null && (!run.before.containsKey(key)
                    || run.before.get(key).getMaterial() == run.after.get(key).getMaterial())) {
                after = before;
            } else {
                after = changes.named().contains(key) ? Map.of() : null;
            }
            if (!markers.isMarker(block.getType())) {
                after = null;
            }
            if (!Objects.equals(before, after)) {
                markers.write(world, key, after == null ? null : new LinkedHashMap<>(after));
                run.paramsBefore.put(key, before == null ? null : new LinkedHashMap<>(before));
                run.paramsAfter.put(key, after == null ? null : new LinkedHashMap<>(after));
                changed = true;
            }
        }
        return changed;
    }

    /** Keeps the memory history to its size: the oldest undo steps go to disk, the oldest redo steps are dropped. */
    private void trim(Session session, Deque<Batch> stack) {
        while (stack.size() > trowel.settings().undoSteps()) {
            Batch old = stack.removeLast();
            if (stack == session.getUndo() && session.getOwner() != null) {
                trowel.historyDisk().push(session.getOwner(), old, false);
            }
        }
    }

    private void record(Session session, Batch run) {
        Deque<Batch> undo = session.getUndo();
        Batch top = undo.peek();
        if (run.stroke != null && top != null && run.stroke.equals(top.stroke)
                && run.lastTick - top.lastTick <= trowel.settings().strokeTicks()) {
            top.absorb(run);
        } else {
            undo.push(run);
            trim(session, undo);
        }
        session.getRedo().clear();
    }

    /**
     * Places the blocks, a few thousand per tick.
     *
     * <p>A block the server refuses is skipped rather than stopping the placing; a world unloaded
     * along the way stops it cleanly.</p>
     *
     * @param record   where to keep the previous state, or {@code null} for an undo
     * @param label    progress shown as a subtitle, or {@code null} to stay quiet
     * @param progress stops placing if the player cancels, or {@code null}
     */
    /** Below this many blocks, an operation is placed at once when nothing else is placing (brush strokes). */
    private static final int AT_ONCE = 1024;

    /** Operations placing their blocks, sharing the budget of each tick. */
    private final java.util.List<Placement> placing = new java.util.ArrayList<>();
    private BukkitTask placer;

    private final class Placement {
        final Player player;
        final World world;
        final UUID worldId;
        final LongArrayList keys;
        final LongFunction<BlockData> wanted;
        final LongFunction<BlockState> tiles;
        final Batch record;
        final String label;
        final Progress progress;
        final Runnable done;
        final Consumer<Throwable> failed;
        final int[] cursor = {0};

        Placement(Player player, World world, LongArrayList keys, LongFunction<BlockData> wanted,
                  LongFunction<BlockState> tiles, Batch record, String label, Progress progress, Runnable done,
                  Consumer<Throwable> failed) {
            this.player = player;
            this.world = world;
            this.worldId = world.getUID();
            this.keys = keys;
            this.wanted = wanted;
            this.tiles = tiles;
            this.record = record;
            this.label = label;
            this.progress = progress;
            this.done = done;
            this.failed = failed;
        }
    }

    /**
     * Places the blocks. Every operation goes through one line: each tick, the block budget
     * ({@code performance.blocks-per-tick}) goes to all the operations placing, in equal shares
     * ({@code performance.shared-budget}, else each gets it whole), and shrinks while the server is
     * behind ({@code performance.lag-slowdown}).
     */
    private void write(Player player, World world, LongArrayList keys, LongFunction<BlockData> wanted,
                       LongFunction<BlockState> tiles, Batch record, String label, Progress progress, Runnable done,
                       Consumer<Throwable> failed) {
        Placement placement = new Placement(player, world, keys, wanted, tiles, record, label, progress, done, failed);
        if (keys.size() <= Math.min(AT_ONCE, budget()) && placing.isEmpty()) {
            try {
                writeSome(world, keys, wanted, tiles, record, placement.cursor, keys.size());
            } catch (Throwable e) {
                failed.accept(e);
                return;
            }
            done.run();
            return;
        }
        placing.add(placement);
        if (placer == null) {
            placer = Bukkit.getScheduler().runTaskTimer(trowel.plugin(), this::placeTick, 0L, 1L);
        }
    }

    /** The blocks the server may place this tick, all operations together. */
    int budget() {
        com.stackmc.trowel.TrowelSettings s = trowel.settings();
        if (!s.slowdown()) {
            return s.blocksPerTick();
        }
        return budget(s.blocksPerTick(), Bukkit.getAverageTickTime(), s.slowdownStartMspt(), s.slowdownFullMspt(),
                s.slowdownMinPercent());
    }

    /**
     * Full budget up to {@code start} ms a tick, then less and less, down to {@code minPercent} of it
     * from {@code full} ms (never below 256 blocks).
     */
    static int budget(int max, double mspt, double start, double full, int minPercent) {
        if (mspt <= start) {
            return max;
        }
        double t = Math.min(1, (mspt - start) / (full - start));
        return Math.max(Math.min(max, 256), (int) (max * (1 - (1 - minPercent / 100.0) * t)));
    }

    private void placeTick() {
        if (placing.isEmpty()) {
            if (placer != null) {
                placer.cancel();
                placer = null;
            }
            return;
        }
        int budget = budget();
        boolean slowed = budget < trowel.settings().blocksPerTick();
        int share = trowel.settings().sharedBudget() ? Math.max(64, budget / placing.size()) : budget;
        int sharing = placing.size();
        for (Placement p : new java.util.ArrayList<>(placing)) {
            try {
                if (Bukkit.getWorld(p.worldId) == null) {
                    placing.remove(p);
                    p.failed.accept(new IllegalArgumentException("the world was closed while placing."));
                    continue;
                }
                if (p.progress != null && p.progress.cancelled()) {
                    placing.remove(p);
                    p.done.run();
                    continue;
                }
                writeSome(p.world, p.keys, p.wanted, p.tiles, p.record, p.cursor, share);
                if (p.cursor[0] < p.keys.size()) {
                    if (p.label != null && p.player.isOnline()) {
                        subtitle(p.player, p.label + ": placing " + (100L * p.cursor[0] / p.keys.size()) + "% ("
                                + Progress.blocks(p.cursor[0]) + " of " + p.keys.size() + ")"
                                + (sharing > 1 ? ", " + sharing + " placing at once" : "")
                                + (slowed ? ", slowed: server busy" : ""), NamedTextColor.AQUA, 25);
                    }
                    continue;
                }
                placing.remove(p);
                p.done.run();
            } catch (Throwable e) {
                placing.remove(p);
                p.failed.accept(e);
            }
        }
    }

    /** Blocks that keep data of their own, by type: asked once per type, then remembered. */
    private static final java.util.Map<org.bukkit.Material, Boolean> HAS_DATA = new java.util.concurrent.ConcurrentHashMap<>();

    static boolean hasData(BlockData data) {
        return HAS_DATA.computeIfAbsent(data.getMaterial(), type -> data.createBlockState() instanceof TileState);
    }

    /**
     * Places blocks within the budget. A block with data of its own (sign, chest, banner, head) keeps
     * it in the history; one placed with data (a paste) gets it.
     */
    private static void writeSome(World world, LongArrayList keys, LongFunction<BlockData> wanted,
                                  LongFunction<BlockState> tiles, Batch record, int[] cursor, int budget) {
        while (budget-- > 0 && cursor[0] < keys.size()) {
            long key = keys.getLong(cursor[0]++);
            BlockData data = wanted.apply(key);
            if (data == null) {
                continue;
            }
            BlockState tile = tiles.apply(key);
            Block block = world.getBlockAt(Keys.x(key), Keys.y(key), Keys.z(key));
            BlockData current = block.getBlockData();
            if (current.equals(data) && tile == null) {
                continue;
            }
            BlockState previous = record == null || !hasData(current) ? null : block.getState(true);
            try {
                block.setBlockData(data, false);
                if (tile != null) {
                    BlockState placed = tile.copy(block.getLocation());
                    placed.setBlockData(data);
                    placed.update(true, false);
                }
            } catch (RuntimeException refused) {
                continue;
            }
            if (record != null) {
                if (!record.before.containsKey(key)) {
                    record.before.put(key, current);
                    if (previous instanceof TileState) {
                        record.tilesBefore.put(key, previous);
                    }
                }
                record.after.put(key, data);
                if (tile != null) {
                    record.tilesAfter.put(key, block.getState(true));
                } else {
                    record.tilesAfter.remove(key);
                }
            }
        }
    }

    // ------------------------------------------------------------------ biomes

    /**
     * Sets the biome of the 4x4x4 cells the selection touches (its shape, when it is not a plain box), then
     * resends the changed chunks so that grass, leaves, water and sky change colour at once.
     *
     * <p>Biomes are stored per cell: a cell at the edge of the selection changes whole, so up to 3
     * blocks past it (the box is already cropped to the buildable area). Chunks load asynchronously
     * first; a cell counts as a block against the size limit.</p>
     */
    public void setBiome(Player player, World world, Box box, Region region, Biome biome) {
        Session session = trowel.session(player);
        if (session.isBusy()) {
            Chat.error(player, "An operation is already running.");
            return;
        }
        int limit = trowel.settings().maxBlocks(player);
        LongArrayList cells = new LongArrayList();
        for (int cx = box.minX() >> 2; cx <= box.maxX() >> 2; cx++) {
            for (int cz = box.minZ() >> 2; cz <= box.maxZ() >> 2; cz++) {
                int x = cx << 2;
                int z = cz << 2;
                for (int cy = box.minY() >> 2; cy <= box.maxY() >> 2; cy++) {
                    int y = cy << 2;
                    if (region != null && !touches(region, box, x, y, z)) {
                        continue;
                    }
                    if (cells.size() >= limit) {
                        Chat.error(player, "Set biome: too many cells, the limit is " + limit
                                + " (a cell is 4x4x4 blocks). Shrink the selection.");
                        return;
                    }
                    cells.add(Keys.pack(x, y, z));
                }
            }
        }
        long chunkCount = (long) ((box.maxX() >> 4) - (box.minX() >> 4) + 1) * ((box.maxZ() >> 4) - (box.minZ() >> 4) + 1);
        if (chunkCount > trowel.settings().maxChunks(player)) {
            Chat.error(player, "Area too large: " + chunkCount + " chunks, the maximum is "
                    + trowel.settings().maxChunks(player) + ".");
            return;
        }
        session.setBusy(true);
        java.util.List<CompletableFuture<?>> loads = new java.util.ArrayList<>();
        for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
            for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
                loads.add(world.getChunkAtAsync(cx, cz));
            }
        }
        CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).whenComplete((done, error) -> onMain(() -> {
            session.setBusy(false);
            afterIdle(player, session);
            if (error != null || Bukkit.getWorld(world.getUID()) == null) {
                if (error != null) {
                    trowel.plugin().getLogger().log(Level.WARNING, "Set biome failed", error);
                }
                Chat.error(player, "Set biome: the chunks could not be loaded, nothing was changed.");
                return;
            }
            Batch run = new Batch(world.getUID(), null, Bukkit.getCurrentTick(), "Set biome");
            for (long key : cells) {
                Biome before = world.getBiome(Keys.x(key), Keys.y(key), Keys.z(key));
                if (!before.equals(biome)) {
                    run.biomesBefore.put(key, before);
                    run.biomesAfter.put(key, biome);
                }
            }
            if (run.isEmpty()) {
                Chat.info(player, "Set biome: nothing to change.");
                return;
            }
            writeBiomes(world, run.biomesAfter);
            trowel.host().changed(world, false);
            record(session, run);
            trowel.audit().change(player, "edit", "Set biome", null, world, run.bounds(), run.biomesAfter.size(), false);
            subtitle(player, "Set biome: " + run.biomesAfter.size() + " cells", NamedTextColor.GREEN, 30);
            Chat.info(player, "Set biome: ", run.biomesAfter.size() + " cells of 4x4x4");
            Chat.hint(player, "//undo to go back.");
            trowel.hud().flash(player, world, run.bounds());
        }));
    }

    /** A block of the 4x4x4 cell starting at x, y, z lies in the box and in the region. */
    static boolean touches(Region region, Box box, int x, int y, int z) {
        for (int dx = 0; dx < 4; dx++) {
            for (int dz = 0; dz < 4; dz++) {
                if (!box.contains(x + dx, box.minY(), z + dz)) {
                    continue;
                }
                int low = Math.max(Math.max(y, box.minY()), region.low(x + dx, z + dz));
                int high = Math.min(Math.min(y + 3, box.maxY()), region.high(x + dx, z + dz));
                if (low <= high) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Sets these biome cells and resends their chunks to the players who see them. */
    private static void writeBiomes(World world, Long2ObjectOpenHashMap<Biome> biomes) {
        LongOpenHashSet chunks = new LongOpenHashSet();
        biomes.forEach((key, biome) -> {
            int x = Keys.x(key);
            int z = Keys.z(key);
            world.setBiome(x, Keys.y(key), z, biome);
            chunks.add(Views.chunkKey(x >> 4, z >> 4));
        });
        for (long chunk : chunks) {
            world.refreshChunk((int) (chunk >> 32), (int) chunk);
        }
    }

    // --------------------------------------------------------------- undo/redo

    public void undo(Player player, int times) {
        step(player, true, Math.max(1, times));
    }

    public void redo(Player player, int times) {
        step(player, false, Math.max(1, times));
    }

    /**
     * Undoes or redoes the last operation.
     *
     * <p>Only in the world where it happened, and where the player stands: otherwise a player
     * who moved to another world could change the one they left.</p>
     */
    private void step(Player player, boolean undo, int times) {
        Session session = trowel.session(player);
        if (session.isBusy()) {
            Chat.error(player, "An operation is already running.");
            return;
        }
        Deque<Batch> from = undo ? session.getUndo() : session.getRedo();
        if (from.isEmpty() && undo && trowel.historyDisk().count(player.getUniqueId()) > 0) {
            session.setBusy(true);
            Chat.info(player, "Reading the older history from disk...");
            trowel.historyDisk().pop(player.getUniqueId(), batch -> {
                session.setBusy(false);
                if (batch == null) {
                    Chat.error(player, "That older operation could not be read back: it is forgotten.");
                    return;
                }
                session.getUndo().addLast(batch);
                if (player.isOnline()) {
                    step(player, true, times);
                }
            });
            return;
        }
        if (from.isEmpty()) {
            Chat.error(player, undo ? "Nothing to undo." : "Nothing to redo.");
            return;
        }
        Batch batch = from.peek();
        World world = Bukkit.getWorld(batch.world);
        if (world == null) {
            from.pop();
            Chat.error(player, "The world of this operation is no longer loaded: it is forgotten.");
            return;
        }
        if (!world.equals(player.getWorld())) {
            Chat.error(player, "This operation happened in another world: go back there to "
                    + (undo ? "undo it." : "redo it."));
            return;
        }
        from.pop();

        Long2ObjectOpenHashMap<BlockData> blocks = undo ? batch.before : batch.after;
        Long2ObjectOpenHashMap<Map<String, String>> params = undo ? batch.paramsBefore : batch.paramsAfter;
        Long2ObjectOpenHashMap<BlockState> tiles = undo ? batch.tilesBefore : batch.tilesAfter;
        session.setBusy(true);
        Progress progress = new Progress();
        session.setRunning(progress);
        String label = undo ? "Undo" : "Redo";
        write(player, world, new LongArrayList(blocks.keySet()), blocks::get, tiles::get, null, label, progress, () -> {
            MarkerSupport markers = trowel.host().markers();
            params.forEach((key, values) -> markers.write(world, key, values));
            swapEntities(world, undo ? batch.entitiesAdded : batch.entitiesRemoved,
                    undo ? batch.entitiesRemoved : batch.entitiesAdded);
            writeBiomes(world, undo ? batch.biomesBefore : batch.biomesAfter);
            trowel.host().changed(world, !params.isEmpty());
            session.setBusy(false);
            afterIdle(player, session);
            session.setRunning(null);
            Deque<Batch> to = undo ? session.getRedo() : session.getUndo();
            to.push(batch);
            trim(session, to);
            Chat.info(player, label + ": ", batch.size() + " blocks");
            Box bounds = batch.bounds();
            trowel.audit().change(player, undo ? "undo" : "redo", batch.label(), batch.stroke(), world,
                    bounds, batch.size(), progress.cancelled());
            if (bounds != null) {
                trowel.hud().flash(player, world, bounds);
            }
            if (progress.cancelled()) {
                Chat.hint(player, label + " stopped by //cancel: " + (undo ? "//redo" : "//undo") + " puts it all back.");
            } else if (times > 1) {
                step(player, undo, times - 1);
            }
        }, e -> abort(player, session, label, e));
    }

    // ------------------------------------------------------------ fine history

    /** The player's history, most recent first. */
    public java.util.List<Batch> history(Player player) {
        return java.util.List.copyOf(trowel.session(player).getUndo());
    }

    /**
     * Undoes a single operation, even if others followed. Blocks a more recent operation touched
     * again do not move: later work is not undone.
     *
     * @param index 1 for the most recent
     */
    public void undoOnly(Player player, int index) {
        Session session = trowel.session(player);
        if (session.isBusy()) {
            Chat.error(player, "An operation is already running.");
            return;
        }
        java.util.List<Batch> list = new java.util.ArrayList<>(session.getUndo());
        if (index < 1 || index > list.size()) {
            Chat.error(player, "There are only " + list.size() + " operation(s) in the history.");
            return;
        }
        Batch target = list.get(index - 1);
        if (!target.world.equals(player.getWorld().getUID())) {
            Chat.error(player, "This operation happened in another world: go back there to undo it.");
            return;
        }
        LongOpenHashSet later = new LongOpenHashSet();
        LongOpenHashSet laterBiomes = new LongOpenHashSet();
        for (Batch newer : list.subList(0, index - 1)) {
            if (newer.world.equals(target.world)) {
                later.addAll(newer.after.keySet());
                later.addAll(newer.paramsAfter.keySet());
                laterBiomes.addAll(newer.biomesAfter.keySet());
            }
        }
        Batch part = new Batch(target.world, null, Bukkit.getCurrentTick(), "Undo of " + target.label);
        moveInto(target, part, key -> !later.contains(key), key -> !laterBiomes.contains(key), false);
        if (target.isEmpty() && target.paramsBefore.isEmpty()) {
            session.getUndo().remove(target);
        }
        revert(player, session, part, later.isEmpty() && laterBiomes.isEmpty() ? null
                : "blocks touched since then are kept as they are.");
    }

    /** Undoes the last {@code count} operations, but only inside this box. */
    public void undoInside(Player player, Box box, int count) {
        Session session = trowel.session(player);
        if (session.isBusy()) {
            Chat.error(player, "An operation is already running.");
            return;
        }
        UUID world = player.getWorld().getUID();
        Batch part = new Batch(world, null, Bukkit.getCurrentTick(), "Undo inside the selection");
        int seen = 0;
        for (Batch batch : new java.util.ArrayList<>(session.getUndo())) {
            if (seen >= count) {
                break;
            }
            if (!batch.world.equals(world)) {
                continue;
            }
            seen++;
            moveInto(batch, part, key -> box.contains(Keys.x(key), Keys.y(key), Keys.z(key)), true);
            if (batch.isEmpty() && batch.paramsBefore.isEmpty()) {
                session.getUndo().remove(batch);
            }
        }
        revert(player, session, part, null);
    }

    /** Undoes the last gesture of this brush, even if other operations followed. */
    public void undoStroke(Player player, String stroke) {
        java.util.List<Batch> list = history(player);
        for (int i = 0; i < list.size(); i++) {
            if (stroke.equals(list.get(i).stroke)) {
                undoOnly(player, i + 1);
                return;
            }
        }
        Chat.error(player, "This brush has nothing in the history.");
    }

    /**
     * Takes the kept blocks out of {@code from} and puts them in {@code part}: their previous
     * state to place, and their current state to be able to redo. Going back in history
     * ({@code older}), the oldest state wins for placing, the most recent for redoing.
     */
    static void moveInto(Batch from, Batch part, java.util.function.LongPredicate keep, boolean older) {
        moveInto(from, part, keep, keep, older);
    }

    /** Same, biome cells being kept by {@code keepBiome}. */
    static void moveInto(Batch from, Batch part, java.util.function.LongPredicate keep,
                         java.util.function.LongPredicate keepBiome, boolean older) {
        for (long key : from.biomesBefore.keySet().toLongArray()) {
            if (!keepBiome.test(key)) {
                continue;
            }
            if (older || !part.biomesBefore.containsKey(key)) {
                part.biomesBefore.put(key, from.biomesBefore.get(key));
            }
            if (!part.biomesAfter.containsKey(key)) {
                part.biomesAfter.put(key, from.biomesAfter.get(key));
            }
            from.biomesBefore.remove(key);
            from.biomesAfter.remove(key);
        }
        for (long key : from.before.keySet().toLongArray()) {
            if (!keep.test(key)) {
                continue;
            }
            if (older || !part.before.containsKey(key)) {
                part.before.put(key, from.before.get(key));
                putOrRemove(part.tilesBefore, key, from.tilesBefore.get(key));
            }
            if (!part.after.containsKey(key)) {
                part.after.put(key, from.after.get(key));
                putOrRemove(part.tilesAfter, key, from.tilesAfter.get(key));
            }
            from.before.remove(key);
            from.after.remove(key);
            from.tilesBefore.remove(key);
            from.tilesAfter.remove(key);
        }
        for (long key : from.paramsBefore.keySet().toLongArray()) {
            if (!keep.test(key)) {
                continue;
            }
            if (older || !part.paramsBefore.containsKey(key)) {
                part.paramsBefore.put(key, from.paramsBefore.get(key));
            }
            if (!part.paramsAfter.containsKey(key)) {
                part.paramsAfter.put(key, from.paramsAfter.get(key));
            }
            from.paramsBefore.remove(key);
            from.paramsAfter.remove(key);
        }
        moveEntities(from.entitiesAdded, part.entitiesAdded, keep);
        moveEntities(from.entitiesRemoved, part.entitiesRemoved, keep);
    }

    private static void moveEntities(java.util.List<EntityCopy.Live> from, java.util.List<EntityCopy.Live> to,
                                     java.util.function.LongPredicate keep) {
        from.removeIf(entity -> {
            EntityCopy at = entity.copy();
            if (!keep.test(Keys.pack((int) Math.floor(at.x()), (int) Math.floor(at.y()), (int) Math.floor(at.z())))) {
                return false;
            }
            to.add(entity);
            return true;
        });
    }

    /**
     * Takes out the entities of {@code gone} and puts back the ones of {@code back}; the ids of
     * the ones put back are updated, so the next step finds them.
     */
    private static void swapEntities(World world, java.util.List<EntityCopy.Live> gone,
                                     java.util.List<EntityCopy.Live> back) {
        for (EntityCopy.Live entity : gone) {
            org.bukkit.entity.Entity there = Bukkit.getEntity(entity.id());
            if (there != null) {
                there.remove();
            }
        }
        for (int i = 0; i < back.size(); i++) {
            UUID id = back.get(i).copy().spawn(world);
            if (id != null) {
                back.set(i, new EntityCopy.Live(id, back.get(i).copy()));
            }
        }
    }

    private static void putOrRemove(Long2ObjectOpenHashMap<BlockState> map, long key, BlockState state) {
        if (state == null) {
            map.remove(key);
        } else {
            map.put(key, state);
        }
    }

    /** Places the previous state of a history part; it can then be redone with //redo. */
    private void revert(Player player, Session session, Batch part, String note) {
        if (part.before.isEmpty() && part.paramsBefore.isEmpty() && part.biomesBefore.isEmpty()
                && part.entitiesAdded.isEmpty() && part.entitiesRemoved.isEmpty()) {
            Chat.error(player, "Nothing to undo here.");
            return;
        }
        World world = Bukkit.getWorld(part.world);
        if (world == null || !world.equals(player.getWorld())) {
            Chat.error(player, "This operation happened in another world: go back there to undo it.");
            return;
        }
        if (session.isBusy()) {
            Chat.error(player, "An operation is already running.");
            return;
        }
        session.setBusy(true);
        Progress progress = new Progress();
        session.setRunning(progress);
        Long2ObjectOpenHashMap<BlockData> blocks = part.before;
        write(player, world, new LongArrayList(blocks.keySet()), blocks::get, part.tilesBefore::get, null, part.label,
                progress, () -> {
            MarkerSupport markers = trowel.host().markers();
            part.paramsBefore.forEach((key, values) -> markers.write(world, key, values));
            swapEntities(world, part.entitiesAdded, part.entitiesRemoved);
            writeBiomes(world, part.biomesBefore);
            trowel.host().changed(world, !part.paramsBefore.isEmpty());
            session.setBusy(false);
            afterIdle(player, session);
            session.setRunning(null);
            session.getRedo().push(part);
            Chat.info(player, part.label + ": ", part.before.isEmpty() && part.paramsBefore.isEmpty()
                    ? part.biomesBefore.size() + " biome cells" : Progress.blocks(part.before.size()));
            trowel.audit().change(player, "undo", part.label, null, world,
                    blocks.isEmpty() && part.paramsBefore.isEmpty() ? Batch.biomeBounds(part.biomesBefore.keySet())
                            : Batch.bounds(blocks.isEmpty() ? part.paramsBefore.keySet() : blocks.keySet()),
                    Math.max(part.before.size(), part.paramsBefore.size()), progress.cancelled());
            if (note != null) {
                Chat.hint(player, note);
            }
            Chat.hint(player, "//redo to go back.");
            Box bounds = !blocks.isEmpty() || !part.paramsBefore.isEmpty()
                    ? Batch.bounds(blocks.isEmpty() ? part.paramsBefore.keySet() : blocks.keySet())
                    : Batch.biomeBounds(part.biomesBefore.keySet());
            if (bounds != null) {
                trowel.hud().flash(player, world, bounds);
            }
        }, e -> abort(player, session, part.label, e));
    }

    public int undoDepth(Player player) {
        return trowel.session(player).getUndo().size();
    }

    /** Operations older than the memory history, waiting on disk. */
    public int diskDepth(Player player) {
        return trowel.historyDisk().count(player.getUniqueId());
    }
}
