/*
 * AllInterest.java - no-filter interest (--algo=all), the 0 ms baseline.
 *
 * Why it exists: in the latency view it sets the floor. Every player is sent the whole world, so the player
 * feed (port 7777) matches the server-decision feed (port 7778) and any delay measured is network and
 * client overhead, not interest-management delay.
 */
package server;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Latency baseline: every entity is visible to every client, every tick. The client therefore already knows where
 * everyone is and a "new entity" never has to wait for the server to announce it (0 ms notification delay).
 * radius() is only what clients may draw as the AOI circle; it does not filter anything.
 */
public final class AllInterest implements InterestManager {
    /** Larger than the world diagonal (1000 x 1000). */
    private static final double DEFAULT_RADIUS = 1500.0;

    private final double radius;

    /** Uses the given radius for drawing only; a non-positive value falls back to DEFAULT_RADIUS. */
    public AllInterest(double radius) {
        this.radius = radius > 0 ? radius : DEFAULT_RADIUS;
    }

    /** Algorithm name for the startup log. */
    @Override
    public String name() {
        return "all";
    }

    /** The drawing radius; it does not filter anything. */
    @Override
    public double radius() {
        return radius;
    }

    /** Returns a copy of every entity in the world. */
    @Override
    public List<Entity> visibleTo(Entity viewer, Collection<Entity> all) {
        return new ArrayList<>(all);
    }
}
