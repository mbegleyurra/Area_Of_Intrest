/*
 * Entity.java - one moving object in the server's world (a bot or a player avatar).
 *
 * Why it exists: entities are what both latency view feeds carry. The player feed (port 7777) sends the
 * id and position of each entity a client may see; the server-decision feed (port 7778) sends all of them,
 * so a client's first sight of an entity can be timed against when the server decided to send it.
 */
package server;

/** A simulated object. Bots wander randomly; player entities are driven by client input. */
public final class Entity {
    public final int id;
    public final boolean bot;
    public double x;
    public double y;
    public double vx;
    public double vy;

    /** Creates an entity with the given id, bot flag and starting position, initially at rest. */
    public Entity(int id, boolean bot, double x, double y) {
        this.id = id;
        this.bot = bot;
        this.x = x;
        this.y = y;
    }
}
