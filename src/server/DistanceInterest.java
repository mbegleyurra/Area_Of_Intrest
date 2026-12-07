/*
 * DistanceInterest.java - plain radius area of interest (--algo=distance, the server default).
 *
 * Why it exists: it is the reference algorithm in the latency view. A player is sent every entity within
 * the radius, ignoring walls, so its player feed (port 7777) can be compared against the server-decision
 * feed (port 7778) and against the ray and all algorithms.
 */
package server;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Baseline algorithm: everything within a circle of the given radius. */
public final class DistanceInterest implements InterestManager {
    private final double radius;

    /** Creates the algorithm with the given AOI radius in world units. */
    public DistanceInterest(double radius) {
        this.radius = radius;
    }

    /** Algorithm name including its radius, for the startup log. */
    @Override
    public String name() {
        return "distance(r=" + radius + ")";
    }

    /** The AOI radius, which is also what clients draw. */
    @Override
    public double radius() {
        return radius;
    }

    /** Returns every entity (including the viewer) within the radius of the viewer. */
    @Override
    public List<Entity> visibleTo(Entity viewer, Collection<Entity> all) {
        double r2 = radius * radius;
        List<Entity> out = new ArrayList<>();
        for (Entity e : all) {
            double dx = e.x - viewer.x;
            double dy = e.y - viewer.y;
            if (dx * dx + dy * dy <= r2) {
                out.add(e);
            }
        }
        return out;
    }
}
