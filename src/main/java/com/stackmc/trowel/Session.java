package com.stackmc.trowel;

import com.stackmc.trowel.api.Box;
import com.stackmc.trowel.engine.Batch;
import com.stackmc.trowel.engine.Clipboard;
import com.stackmc.trowel.geom.ConvexHull;
import com.stackmc.trowel.geom.Polygon;
import com.stackmc.trowel.geom.Region;
import lombok.Getter;
import lombok.Setter;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.ArrayDeque;
import java.util.Deque;

/** What Trowel remembers about a player: selection, history, clipboard. */
@Getter
@Setter
public final class Session {

    /** The player, set when the session is made: the history leaving memory goes to their files. */
    private java.util.UUID owner;
    private boolean busy;
    /** Co-editing: see the selection and cursor of the other builders in the same world (off until asked). */
    private boolean coeditShow;
    /** Co-editing: show ours to the others. */
    private boolean coeditShare = true;
    /** Progress of the running operation, for //cancel; {@code null} when idle. */
    private com.stackmc.trowel.engine.Progress running;
    private final Deque<Batch> undo = new ArrayDeque<>();
    private final Deque<Batch> redo = new ArrayDeque<>();
    private Clipboard clipboard;
    /** A brush stroke asked for while an operation was running: it runs right after. */
    private com.stackmc.trowel.engine.Engine.Job pendingStroke;
    /** The clipboards before the current one, newest first (//clipboard). */
    private final Deque<Clipboard> clipboardHistory = new ArrayDeque<>();
    /** Clipboards kept under a name for the session (//clipboard save). */
    private final java.util.Map<String, Clipboard> namedClipboards = new java.util.LinkedHashMap<>();
    /**
     * //rotate always turns the clipboard as it was before the first rotation, by the total angle:
     * free angles are approximate, and turning an already turned copy would add the errors up.
     */
    private Clipboard unrotated;
    private Clipboard rotated;
    private double rotation;

    private Location pos1;
    private Location pos2;
    /**
     * Points of a polygonal selection, in the order they were placed. The selection box is their
     * bounds; the polygon holds while the box keeps them horizontally (see {@link #polygon}).
     */
    private final java.util.List<Location> polygonPoints = new java.util.ArrayList<>();
    /**
     * What the selection box holds. {@code CYLINDER} and {@code SPHERE} are inscribed in the box,
     * so they follow //expand and //shift; {@code CONVEX} is the hull of {@link #convexPoints}, held
     * while the box keeps their bounds, like the polygon.
     */
    private Shape shape = Shape.CUBOID;
    private final java.util.List<Location> convexPoints = new java.util.ArrayList<>();
    @lombok.Getter(lombok.AccessLevel.NONE)
    @lombok.Setter(lombok.AccessLevel.NONE)
    private ConvexHull hull;
    /** Spline waypoints, in the order they were placed. */
    private final java.util.List<Location> points = new java.util.ArrayList<>();
    /** The frames of a loft: each is a loop of points. */
    private final java.util.List<java.util.List<Location>> frames = new java.util.ArrayList<>();
    /** The //text font. */
    private String font = "SansSerif";

    /** Mask applied to every operation, or {@code null}. */
    private String globalMask;
    /** //gsmask: what //copy, //cut, //move and //stack take from the source; {@code null}: everything. */
    private String sourceMask;
    /** {@code false}: operations never replace a marker. */
    private boolean editMarkers;
    /** Walk and fly through blocks in creative. */
    private boolean noclip;
    /** Blocks placed or broken by hand do not update their neighbours, and placed sand stays put. */
    private boolean noPhysics;
    /** Chosen with //flyspeed and //walkspeed; {@code null}: vanilla. */
    private Float flySpeed;
    private Float walkSpeed;
    /** Held at the vanilla speeds by a plugin (see {@link com.stackmc.trowel.api.TrowelApi#lockSpeeds}). */
    private boolean speedsLocked;

    /** The property the debug stick changes, by block type. */
    private final java.util.Map<org.bukkit.Material, String> debugProperties = new java.util.HashMap<>();

    private String lastPattern = "stone";
    private String lastMask = "";
    private int lastBrushTick = Integer.MIN_VALUE;
    private int lastWandTick = Integer.MIN_VALUE;
    private int showSelectionUntil = Integer.MIN_VALUE;

    /**
     * {@code true} if {@code last} is less than {@code window} ticks old.
     *
     * <p>As a {@code long}: the first call starts from {@link Integer#MIN_VALUE}, and an
     * {@code int} subtraction would overflow into negatives, making every click look like the
     * previous one just happened.</p>
     */
    public enum Shape { CUBOID, CYLINDER, SPHERE, CONVEX }

    public static boolean recent(int last, int now, int window) {
        return (long) now - last < window;
    }

    /** The selection, if both its corners are set in this world. */
    public Box selection(World world) {
        if (pos1 == null || pos2 == null || world == null
                || !world.equals(pos1.getWorld()) || !world.equals(pos2.getWorld())) {
            return null;
        }
        return new Box(pos1.getBlockX(), pos1.getBlockY(), pos1.getBlockZ(),
                pos2.getBlockX(), pos2.getBlockY(), pos2.getBlockZ());
    }

    public void select(World world, Box box) {
        pos1 = new Location(world, box.minX(), box.minY(), box.minZ());
        pos2 = new Location(world, box.maxX(), box.maxY(), box.maxZ());
    }

    /** Shifts the selection with its shape: polygon and convex points follow. */
    public void translate(World world, int dx, int dy, int dz) {
        boolean polygonal = polygonal(world);
        boolean convex = convex(world);
        Box box = selection(world);
        if (box == null) {
            return;
        }
        select(world, box.shift(dx, dy, dz));
        if (polygonal) {
            polygonPoints.replaceAll(point -> point.clone().add(dx, dy, dz));
        }
        if (convex) {
            convexPoints.replaceAll(point -> point.clone().add(dx, dy, dz));
            hull = null;
        }
    }

    public void clearSelection() {
        pos1 = null;
        pos2 = null;
        resetShape();
    }

    /** Back to a plain box: forgets the polygon, the convex points and the round shapes. */
    public void resetShape() {
        polygonPoints.clear();
        convexPoints.clear();
        hull = null;
        shape = Shape.CUBOID;
    }

    /** Makes the selection box a cylinder or a sphere inscribed in it, or a plain box again. */
    public void setShape(Shape shape) {
        resetShape();
        this.shape = shape;
    }

    /** The shape inside the selection box, or {@code null} when it is the whole box. */
    public Region region(World world) {
        Box box = selection(world);
        if (box == null) {
            return null;
        }
        Polygon polygon = polygon(world);
        if (polygon != null) {
            return Region.prism(polygon, box);
        }
        return switch (shape) {
            case CYLINDER -> Region.cylinder(box);
            case SPHERE -> Region.ellipsoid(box);
            case CONVEX -> convex(world) ? hull() : null;
            case CUBOID -> null;
        };
    }

    /** What the selection is, for messages: "Cylinder", "Polygon of 5 points"... */
    public String describe(World world) {
        if (polygonal(world)) {
            return "Polygon of " + polygonPoints.size() + " points";
        }
        return switch (shape) {
            case CYLINDER -> "Cylinder";
            case SPHERE -> "Sphere";
            case CONVEX -> convex(world) ? "Convex of " + convexPoints.size() + " points" : "Selection";
            case CUBOID -> "Selection";
        };
    }

    /** {@code true} if the selection is a convex hull: its box has the bounds of the convex points. */
    public boolean convex(World world) {
        Box box = selection(world);
        if (box == null || shape != Shape.CONVEX || convexPoints.isEmpty()) {
            return false;
        }
        Box bounds = null;
        for (Location point : convexPoints) {
            if (!world.equals(point.getWorld())) {
                return false;
            }
            Box one = new Box(point.getBlockX(), point.getBlockY(), point.getBlockZ(),
                    point.getBlockX(), point.getBlockY(), point.getBlockZ());
            bounds = bounds == null ? one : bounds.union(one);
        }
        return box.equals(bounds);
    }

    private ConvexHull hull() {
        if (hull == null) {
            int[][] points = new int[convexPoints.size()][];
            for (int i = 0; i < points.length; i++) {
                Location point = convexPoints.get(i);
                points[i] = new int[]{point.getBlockX(), point.getBlockY(), point.getBlockZ()};
            }
            hull = new ConvexHull(points);
        }
        return hull;
    }

    /** Adds a point to the convex selection, starting a new one if the selection was something else. Returns the count. */
    public int addConvexPoint(Location point) {
        World world = point.getWorld();
        boolean going = convex(world);
        if (!going) {
            setShape(Shape.CONVEX);
        }
        if (convexPoints.size() >= ConvexHull.MAX_POINTS) {
            throw new IllegalArgumentException("A convex selection has at most " + ConvexHull.MAX_POINTS
                    + " points: left click removes the last one.");
        }
        convexPoints.add(point.toBlockLocation());
        hull = null;
        Box added = new Box(point.getBlockX(), point.getBlockY(), point.getBlockZ(),
                point.getBlockX(), point.getBlockY(), point.getBlockZ());
        select(world, going ? selection(world).union(added) : added);
        return convexPoints.size();
    }

    /** Removes the last point of the convex selection. Returns the count left. */
    public int removeConvexPoint(World world) {
        if (!convex(world)) {
            throw new IllegalArgumentException("No convex selection: //sel convex starts one.");
        }
        convexPoints.removeLast();
        hull = null;
        if (convexPoints.isEmpty()) {
            pos1 = null;
            pos2 = null;
            return 0;
        }
        Box bounds = null;
        for (Location point : convexPoints) {
            Box one = new Box(point.getBlockX(), point.getBlockY(), point.getBlockZ(),
                    point.getBlockX(), point.getBlockY(), point.getBlockZ());
            bounds = bounds == null ? one : bounds.union(one);
        }
        select(world, bounds);
        return convexPoints.size();
    }

    /**
     * {@code true} if the selection is a polygon: its box has the horizontal bounds of the points.
     * //expand vert keeps the polygon; pushing a side or clicking a corner makes it a box again.
     */
    public boolean polygonal(World world) {
        Box box = selection(world);
        if (box == null || polygonPoints.isEmpty()) {
            return false;
        }
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (Location point : polygonPoints) {
            if (!world.equals(point.getWorld())) {
                return false;
            }
            minX = Math.min(minX, point.getBlockX());
            maxX = Math.max(maxX, point.getBlockX());
            minZ = Math.min(minZ, point.getBlockZ());
            maxZ = Math.max(maxZ, point.getBlockZ());
        }
        return box.minX() == minX && box.maxX() == maxX && box.minZ() == minZ && box.maxZ() == maxZ;
    }

    /** The polygon of the selection, or {@code null} when it is a plain box. */
    public Polygon polygon(World world) {
        if (!polygonal(world)) {
            return null;
        }
        int[] xs = new int[polygonPoints.size()];
        int[] zs = new int[polygonPoints.size()];
        for (int i = 0; i < xs.length; i++) {
            xs[i] = polygonPoints.get(i).getBlockX();
            zs[i] = polygonPoints.get(i).getBlockZ();
        }
        return new Polygon(xs, zs);
    }

    /** Adds a point to the polygon, starting a new one if the selection was a box. Returns the count. */
    public int addPolygonPoint(Location point) {
        World world = point.getWorld();
        boolean going = polygonal(world);
        if (!going) {
            resetShape();
        }
        if (polygonPoints.size() >= Polygon.MAX_POINTS) {
            throw new IllegalArgumentException("A polygon has at most " + Polygon.MAX_POINTS
                    + " points: left click removes the last one.");
        }
        polygonPoints.add(point.toBlockLocation());
        Box added = new Box(point.getBlockX(), point.getBlockY(), point.getBlockZ(),
                point.getBlockX(), point.getBlockY(), point.getBlockZ());
        select(world, going ? selection(world).union(added) : added);
        return polygonPoints.size();
    }

    /** Removes the last point of the polygon, keeping the height of the selection. Returns the count left. */
    public int removePolygonPoint(World world) {
        if (!polygonal(world)) {
            throw new IllegalArgumentException("No polygon selection: //poly gives its wand.");
        }
        Box box = selection(world);
        polygonPoints.removeLast();
        if (polygonPoints.isEmpty()) {
            clearSelection();
            return 0;
        }
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (Location point : polygonPoints) {
            minX = Math.min(minX, point.getBlockX());
            maxX = Math.max(maxX, point.getBlockX());
            minZ = Math.min(minZ, point.getBlockZ());
            maxZ = Math.max(maxZ, point.getBlockZ());
        }
        select(world, new Box(minX, box.minY(), minZ, maxX, box.maxY(), maxZ));
        return polygonPoints.size();
    }

    public String getSourceMask() {
        return sourceMask;
    }

    public void setSourceMask(String sourceMask) {
        this.sourceMask = sourceMask;
    }

    /** A point picked up with a wand, waiting to be put down elsewhere: which list, which frame, which point. */
    public record Grab(String kind, int frame, int index) {
    }

    private Grab grabbed;

    public Grab getGrabbed() {
        return grabbed;
    }

    public void setGrabbed(Grab grabbed) {
        this.grabbed = grabbed;
    }

    /**
     * The spline or loft point nearest to this block, within {@code reach} blocks, or {@code null}.
     * Spline points: kind "point"; loft points: kind "loft" with their frame.
     */
    public Grab nearestPoint(Location at, double reach) {
        Grab best = null;
        double bestDistance = reach * reach;
        for (int i = 0; i < points.size(); i++) {
            double d = distance(points.get(i), at);
            if (d <= bestDistance) {
                bestDistance = d;
                best = new Grab("point", 0, i);
            }
        }
        for (int f = 0; f < frames.size(); f++) {
            java.util.List<Location> frame = frames.get(f);
            for (int i = 0; i < frame.size(); i++) {
                double d = distance(frame.get(i), at);
                if (d <= bestDistance) {
                    bestDistance = d;
                    best = new Grab("loft", f, i);
                }
            }
        }
        return best;
    }

    /** The polygon or convex point nearest to this block, within {@code reach} blocks, or {@code null}. */
    public Grab nearestShapePoint(Location at, double reach) {
        boolean convex = shape == Shape.CONVEX;
        java.util.List<Location> list = convex ? convexPoints : polygonPoints;
        Grab best = null;
        double bestDistance = reach * reach;
        for (int i = 0; i < list.size(); i++) {
            double d = distance(list.get(i), at);
            if (d <= bestDistance) {
                bestDistance = d;
                best = new Grab(convex ? "convex" : "poly", 0, i);
            }
        }
        return best;
    }

    private static double distance(Location a, Location b) {
        if (a.getWorld() == null || !a.getWorld().equals(b.getWorld())) {
            return Double.MAX_VALUE;
        }
        double dx = a.getBlockX() - b.getBlockX();
        double dy = a.getBlockY() - b.getBlockY();
        double dz = a.getBlockZ() - b.getBlockZ();
        return dx * dx + dy * dy + dz * dz;
    }

    /** Puts a picked up point at this block. Returns its number, from 1. */
    public int movePoint(Grab grab, Location to) {
        Location block = to.toBlockLocation();
        World world = to.getWorld();
        switch (grab.kind()) {
            case "point" -> {
                check(grab.index(), points.size());
                points.set(grab.index(), block);
            }
            case "loft" -> {
                if (grab.frame() < 0 || grab.frame() >= frames.size()) {
                    throw new IllegalArgumentException("That loft frame no longer exists.");
                }
                check(grab.index(), frames.get(grab.frame()).size());
                frames.get(grab.frame()).set(grab.index(), block);
            }
            case "poly" -> {
                if (!polygonal(world)) {
                    throw new IllegalArgumentException("No polygon selection here.");
                }
                check(grab.index(), polygonPoints.size());
                Box box = selection(world);
                polygonPoints.set(grab.index(), block);
                int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
                for (Location point : polygonPoints) {
                    minX = Math.min(minX, point.getBlockX());
                    maxX = Math.max(maxX, point.getBlockX());
                    minZ = Math.min(minZ, point.getBlockZ());
                    maxZ = Math.max(maxZ, point.getBlockZ());
                }
                select(world, new Box(minX, Math.min(box.minY(), block.getBlockY()), minZ, maxX,
                        Math.max(box.maxY(), block.getBlockY()), maxZ));
            }
            case "convex" -> {
                if (!convex(world)) {
                    throw new IllegalArgumentException("No convex selection here.");
                }
                check(grab.index(), convexPoints.size());
                convexPoints.set(grab.index(), block);
                hull = null;
                Box bounds = null;
                for (Location point : convexPoints) {
                    Box one = new Box(point.getBlockX(), point.getBlockY(), point.getBlockZ(),
                            point.getBlockX(), point.getBlockY(), point.getBlockZ());
                    bounds = bounds == null ? one : bounds.union(one);
                }
                select(world, bounds);
            }
            default -> throw new IllegalArgumentException("Unknown point kind: " + grab.kind());
        }
        return grab.index() + 1;
    }

    private static void check(int index, int size) {
        if (index < 0 || index >= size) {
            throw new IllegalArgumentException("That point no longer exists.");
        }
    }

    public static final int CLIPBOARD_HISTORY = 8;

    /** A new clipboard from //copy, //cut or the library: the current one goes into the history. */
    public void takeClipboard(Clipboard next) {
        if (clipboard != null && clipboard != next) {
            clipboardHistory.remove(clipboard);
            clipboardHistory.push(clipboard);
            while (clipboardHistory.size() > CLIPBOARD_HISTORY) {
                clipboardHistory.removeLast();
            }
        }
        clipboard = next;
    }
}
