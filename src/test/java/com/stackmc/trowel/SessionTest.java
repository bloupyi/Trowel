package com.stackmc.trowel;

import com.stackmc.trowel.api.Box;
import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionTest {

    @Test
    @DisplayName("The first click is never taken for a duplicate, even starting from Integer.MIN_VALUE")
    void firstClickPasses() {
        assertFalse(Session.recent(Integer.MIN_VALUE, 12_000, 3));
        assertFalse(Session.recent(Integer.MIN_VALUE, 0, 3));
    }

    @Test
    @DisplayName("Two clicks less than three ticks apart are a duplicate")
    void doubleClickIsIgnored() {
        assertTrue(Session.recent(100, 101, 3));
        assertTrue(Session.recent(100, 102, 3));
        assertFalse(Session.recent(100, 103, 3));
        assertFalse(Session.recent(100, 104, 3));
    }

    private static World world() {
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> null;
                });
    }

    @Test
    @DisplayName("Shifting a polygon or convex selection keeps its shape")
    void translateKeepsShape() {
        World world = world();
        Session session = new Session();
        session.addPolygonPoint(new Location(world, 0, 64, 0));
        session.addPolygonPoint(new Location(world, 10, 64, 0));
        session.addPolygonPoint(new Location(world, 0, 64, 10));
        session.translate(world, 5, 2, -3);
        assertTrue(session.polygonal(world));
        assertEquals(new Box(5, 66, -3, 15, 66, 7), session.selection(world));
        assertTrue(session.polygon(world).contains(6, -2));
        assertFalse(session.polygon(world).contains(14, 6));

        session.clearSelection();
        session.setShape(Session.Shape.CONVEX);
        session.addConvexPoint(new Location(world, 0, 0, 0));
        session.addConvexPoint(new Location(world, 4, 4, 4));
        session.addConvexPoint(new Location(world, 4, 0, 0));
        session.addConvexPoint(new Location(world, 0, 4, 0));
        session.translate(world, 1, 1, 1);
        assertTrue(session.convex(world));
        assertNotNull(session.region(world));
        assertEquals(new Box(1, 1, 1, 5, 5, 5), session.selection(world));
    }
}
