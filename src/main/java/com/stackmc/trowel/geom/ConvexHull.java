package com.stackmc.trowel.geom;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The convex hull of blocks, rasterized once into columns.
 *
 * <p>A block is inside when its center is at most half a block outside every face: the clicked
 * blocks always belong to it, and flat or straight hulls (points on one plane or one line) stay
 * a solid layer one block thick instead of a sieve.</p>
 *
 * <p>Faces are found by brute force: every plane through three points, or through two points and
 * an axis, or one point and two axes, that leaves all the points on one side. Cubic in the number
 * of points, which {@link #MAX_POINTS} keeps small.</p>
 */
public final class ConvexHull implements Region {

    public static final int MAX_POINTS = 100;
    private static final double SLACK = 0.5 + 1e-9;

    private final int minX;
    private final int minZ;
    private final int depth;
    private final int[] lows;
    private final int[] highs;

    public ConvexHull(int[][] points) {
        if (points.length == 0) {
            throw new IllegalArgumentException("A convex selection needs points.");
        }
        int loX = Integer.MAX_VALUE, hiX = Integer.MIN_VALUE, loY = Integer.MAX_VALUE, hiY = Integer.MIN_VALUE;
        int loZ = Integer.MAX_VALUE, hiZ = Integer.MIN_VALUE;
        for (int[] p : points) {
            loX = Math.min(loX, p[0]);
            hiX = Math.max(hiX, p[0]);
            loY = Math.min(loY, p[1]);
            hiY = Math.max(hiY, p[1]);
            loZ = Math.min(loZ, p[2]);
            hiZ = Math.max(hiZ, p[2]);
        }
        // Relative to the lowest corner: the products of world coordinates would overflow.
        int[][] relative = new int[points.length][];
        for (int i = 0; i < points.length; i++) {
            relative[i] = new int[]{points[i][0] - loX, points[i][1] - loY, points[i][2] - loZ};
        }
        List<double[]> faces = faces(relative);
        minX = loX;
        minZ = loZ;
        int width = hiX - loX + 1;
        depth = hiZ - loZ + 1;
        lows = new int[width * depth];
        highs = new int[width * depth];
        for (int i = 0; i < width; i++) {
            for (int k = 0; k < depth; k++) {
                double x = i;
                double z = k;
                double low = 0;
                double high = hiY - loY;
                for (double[] f : faces) {
                    // f[0] x + f[1] y + f[2] z <= f[3] + SLACK, solved for y.
                    double rest = f[3] + SLACK - f[0] * x - f[2] * z;
                    if (Math.abs(f[1]) < 1e-12) {
                        if (rest < 0) {
                            low = 1;
                            high = 0;
                            break;
                        }
                    } else if (f[1] > 0) {
                        high = Math.min(high, rest / f[1]);
                    } else {
                        low = Math.max(low, rest / f[1]);
                    }
                }
                lows[i * depth + k] = loY + (int) Math.ceil(low - 1e-9);
                highs[i * depth + k] = loY + (int) Math.floor(high + 1e-9);
                if (low > high) {
                    lows[i * depth + k] = 1;
                    highs[i * depth + k] = 0;
                }
            }
        }
    }

    /** Supporting planes as {@code {nx, ny, nz, d}}, unit normal pointing out: inside is {@code n.p <= d}. */
    private static List<double[]> faces(int[][] points) {
        List<double[]> faces = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int n = points.length;
        int[][] axes = {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
        for (int i = 0; i < n; i++) {
            for (int a = 0; a < 3; a++) {
                for (int b = a + 1; b < 3; b++) {
                    tryPlane(points, points[i], axes[a], axes[b], faces, seen);
                }
            }
            for (int j = i + 1; j < n; j++) {
                int[] ij = sub(points[j], points[i]);
                for (int[] axis : axes) {
                    tryPlane(points, points[i], ij, axis, faces, seen);
                }
                for (int k = j + 1; k < n; k++) {
                    tryPlane(points, points[i], ij, sub(points[k], points[i]), faces, seen);
                }
            }
        }
        return faces;
    }

    private static int[] sub(int[] a, int[] b) {
        return new int[]{a[0] - b[0], a[1] - b[1], a[2] - b[2]};
    }

    /** The plane through {@code origin} spanned by {@code u} and {@code v}, kept if all points lie on one side. */
    private static void tryPlane(int[][] points, int[] origin, int[] u, int[] v, List<double[]> faces, Set<String> seen) {
        long nx = (long) u[1] * v[2] - (long) u[2] * v[1];
        long ny = (long) u[2] * v[0] - (long) u[0] * v[2];
        long nz = (long) u[0] * v[1] - (long) u[1] * v[0];
        if (nx == 0 && ny == 0 && nz == 0) {
            return;
        }
        long d = nx * origin[0] + ny * origin[1] + nz * origin[2];
        boolean above = false;
        boolean below = false;
        for (int[] p : points) {
            long s = nx * p[0] + ny * p[1] + nz * p[2] - d;
            above |= s > 0;
            below |= s < 0;
            if (above && below) {
                return;
            }
        }
        // Points all on the plane: it bounds the hull from both sides.
        if (!above) {
            add(nx, ny, nz, d, faces, seen);
        }
        if (!below) {
            add(-nx, -ny, -nz, -d, faces, seen);
        }
    }

    private static void add(long nx, long ny, long nz, long d, List<double[]> faces, Set<String> seen) {
        long g = gcd(gcd(Math.abs(nx), Math.abs(ny)), gcd(Math.abs(nz), Math.abs(d)));
        if (!seen.add(nx / g + " " + ny / g + " " + nz / g + " " + d / g)) {
            return;
        }
        double length = Math.sqrt((double) nx * nx + (double) ny * ny + (double) nz * nz);
        faces.add(new double[]{nx / length, ny / length, nz / length, d / length});
    }

    private static long gcd(long a, long b) {
        while (b != 0) {
            long t = a % b;
            a = b;
            b = t;
        }
        return a;
    }

    @Override
    public int low(int x, int z) {
        int i = x - minX;
        int k = z - minZ;
        return i >= 0 && k >= 0 && k < depth && i * depth + k < lows.length ? lows[i * depth + k] : 1;
    }

    @Override
    public int high(int x, int z) {
        int i = x - minX;
        int k = z - minZ;
        return i >= 0 && k >= 0 && k < depth && i * depth + k < highs.length ? highs[i * depth + k] : 0;
    }
}
