package com.stackmc.trowel.geom;

import com.stackmc.trowel.api.Box;

/**
 * A selection that is not a plain box, within its box, seen as columns: in each column the blocks
 * from {@link #low} to {@link #high}, none when {@code low > high}.
 */
public interface Region {

    int low(int x, int z);

    int high(int x, int z);

    default boolean contains(int x, int y, int z) {
        return y >= low(x, z) && y <= high(x, z);
    }

    /** Blocks inside. */
    default long volume(Box box) {
        long count = 0;
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                count += Math.max(0, Math.min(high(x, z), box.maxY()) - Math.max(low(x, z), box.minY()) + 1);
            }
        }
        return count;
    }

    /** The polygon, over the height of the box. */
    static Region prism(Polygon polygon, Box box) {
        return new Region() {
            public int low(int x, int z) {
                return polygon.contains(x, z) ? box.minY() : box.maxY() + 1;
            }

            public int high(int x, int z) {
                return box.maxY();
            }
        };
    }

    /** The upright cylinder inscribed in the box, elliptic if the box is not square. */
    static Region cylinder(Box box) {
        double cx = (box.minX() + box.maxX()) / 2.0;
        double cz = (box.minZ() + box.maxZ()) / 2.0;
        double ax = box.width() / 2.0;
        double az = box.depth() / 2.0;
        return new Region() {
            public int low(int x, int z) {
                double u = (x - cx) / ax;
                double w = (z - cz) / az;
                return u * u + w * w <= 1 ? box.minY() : box.maxY() + 1;
            }

            public int high(int x, int z) {
                return box.maxY();
            }
        };
    }

    /** The ellipsoid inscribed in the box: a sphere in a cube, as //sphere draws it. */
    static Region ellipsoid(Box box) {
        double cx = (box.minX() + box.maxX()) / 2.0;
        double cy = (box.minY() + box.maxY()) / 2.0;
        double cz = (box.minZ() + box.maxZ()) / 2.0;
        double ax = box.width() / 2.0;
        double ay = box.height() / 2.0;
        double az = box.depth() / 2.0;
        return new Region() {
            private double half(int x, int z) {
                double u = (x - cx) / ax;
                double w = (z - cz) / az;
                double left = 1 - u * u - w * w;
                return left < 0 ? -1 : ay * Math.sqrt(left);
            }

            public int low(int x, int z) {
                double h = half(x, z);
                return h < 0 ? box.maxY() + 1 : (int) Math.ceil(cy - h);
            }

            public int high(int x, int z) {
                double h = half(x, z);
                return h < 0 ? box.minY() - 1 : (int) Math.floor(cy + h);
            }
        };
    }
}
