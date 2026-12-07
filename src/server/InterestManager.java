/*
 * InterestManager.java - the plug-in point for area-of-interest algorithms.
 *
 * Why it exists: the latency view compares how quickly a client learns about new entities under different
 * algorithms. GameServer calls visibleTo once per player per tick; its result is what goes out on the
 * player feed (port 7777) and what is reported as the server's decision on the spectator feed (port 7778).
 */
package server;

import java.util.Collection;
import java.util.List;

/**
 * Pluggable area-of-interest algorithm. Given a viewer and every entity in the world,
 * return the entities the viewer should be told about this tick.
 * Add new algorithms (grid, hexagonal, ray visibility, ...) by implementing this interface.
 */
public interface InterestManager {
    /** Human-readable algorithm name, printed in the server's startup log. */
    String name();

    /** Radius the client may draw as the viewer's area of interest. */
    double radius();

    /** Returns the entities the viewer should be sent this tick. */
    List<Entity> visibleTo(Entity viewer, Collection<Entity> all);
}
